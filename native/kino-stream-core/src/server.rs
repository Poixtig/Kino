// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
use std::convert::Infallible;
use std::net::SocketAddr;
use std::sync::atomic::AtomicU64;
use std::sync::Arc;

use bytes::Bytes;
use dashmap::DashMap;
use http_body_util::combinators::UnsyncBoxBody;
use http_body_util::{BodyExt, Empty, Full, StreamBody};
use hyper::body::Frame;
use hyper::header::{HeaderValue, ACCEPT_RANGES, CONTENT_LENGTH, CONTENT_RANGE, CONTENT_TYPE, RANGE};
use hyper::server::conn::http1;
use hyper::service::service_fn;
use hyper::{Method, Request, Response, StatusCode};
use hyper_util::rt::TokioIo;
use reqwest::Client;
use tokio::net::TcpListener;

use crate::fetcher::{probe_session, spawn_sliding_stream};
use crate::iso_stream::{spawn_iso_virtual_stream, IsoSessionMeta};
use crate::iso_ts::M2TS_PACKET_SIZE;
use crate::ring_cache::RingBlockCache;
use crate::session::StreamSession;

pub struct ServerState {
    pub auth_token: String,
    pub client: Client,
    pub sessions: DashMap<String, Arc<StreamSession>>,
    pub iso_sessions: DashMap<String, Arc<IsoSessionMeta>>,
    pub cache: Arc<RingBlockCache>,
    pub global_bytes: Arc<AtomicU64>,
}

pub async fn start_loopback_server(state: Arc<ServerState>) -> Result<u16, String> {
    let addr: SocketAddr = ([127, 0, 0, 1], 0).into();
    let listener = TcpListener::bind(addr)
        .await
        .map_err(|e| format!("bind 127.0.0.1:0 failed: {e}"))?;
    let port = listener
        .local_addr()
        .map_err(|e| format!("local_addr failed: {e}"))?
        .port();

    let conn_limit = Arc::new(tokio::sync::Semaphore::new(64));
    tokio::spawn(async move {
        loop {
            let Ok((stream, _peer)) = listener.accept().await else {
                continue;
            };
            let Ok(permit) = conn_limit.clone().try_acquire_owned() else {
                drop(stream);
                continue;
            };
            let _ = stream.set_nodelay(true);
            let io = TokioIo::new(stream);
            let st = state.clone();
            tokio::spawn(async move {
                let _permit = permit;
                let svc = service_fn(move |req| handle_request(req, st.clone()));
                let _ = http1::Builder::new()
                    .keep_alive(true)
                    .serve_connection(io, svc)
                    .await;
            });
        }
    });

    Ok(port)
}

fn text_response(status: StatusCode, msg: &'static str) -> Response<UnsyncBoxBody<Bytes, Infallible>> {
    let mut resp = Response::new(Full::new(Bytes::from_static(msg.as_bytes())).boxed_unsync());
    *resp.status_mut() = status;
    resp
}

fn parse_client_range(header: Option<&str>, total: u64) -> Option<(u64, u64)> {
    let trimmed = header?.trim();
    let prefix = trimmed.get(..6)?;
    if !prefix.eq_ignore_ascii_case("bytes=") {
        return None;
    }
    let raw = trimmed.get(6..)?;
    let first = raw.split(',').next()?.trim();
    let (s, e) = first.split_once('-')?;
    if s.is_empty() {
        let suffix: u64 = e.parse().ok()?;
        if suffix == 0 || total == 0 {
            return None;
        }
        let start = total.saturating_sub(suffix);
        return Some((start, total - 1));
    }
    let start: u64 = s.parse().ok()?;
    if start >= total {
        return None;
    }
    let end = if e.is_empty() {
        total - 1
    } else {
        e.parse::<u64>().ok()?.min(total - 1)
    };
    if start <= end {
        Some((start, end))
    } else {
        None
    }
}

fn extract_query_param<'a>(query: &'a str, key: &str) -> Option<&'a str> {
    for pair in query.split('&') {
        if let Some((k, v)) = pair.split_once('=') {
            if k == key {
                return Some(v);
            }
        }
    }
    None
}

fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    let mut diff = a.len() ^ b.len();
    let max_len = a.len().max(b.len());
    for i in 0..max_len {
        let ba = a.get(i).copied().unwrap_or(0);
        let bb = b.get(i).copied().unwrap_or(0);
        diff |= (ba ^ bb) as usize;
    }
    diff == 0
}

async fn handle_request(
    req: Request<hyper::body::Incoming>,
    state: Arc<ServerState>,
) -> Result<Response<UnsyncBoxBody<Bytes, Infallible>>, Infallible> {
    let method = req.method().clone();
    if method != Method::GET && method != Method::HEAD {
        return Ok(text_response(StatusCode::METHOD_NOT_ALLOWED, "Method Not Allowed"));
    }

    let uri = req.uri();
    let path = uri.path();
    let query = uri.query().unwrap_or("");
    let Some(token) = extract_query_param(query, "_rs_token") else {
        return Ok(text_response(StatusCode::FORBIDDEN, "Missing token"));
    };
    if !ct_eq(token.as_bytes(), state.auth_token.as_bytes()) {
        return Ok(text_response(StatusCode::FORBIDDEN, "Invalid token"));
    }

    if let Some(iso_rest) = path.strip_prefix("/iso/") {
        return Ok(handle_iso_request(method, iso_rest, &req, state).await);
    }

    let Some(sid) = path.strip_prefix("/rstream/") else {
        return Ok(text_response(StatusCode::NOT_FOUND, "Not Found"));
    };
    if sid.is_empty() || sid.contains('/') {
        return Ok(text_response(StatusCode::BAD_REQUEST, "Invalid sid"));
    }

    let Some(session_ref) = state.sessions.get(sid) else {
        return Ok(text_response(StatusCode::NOT_FOUND, "Session not found"));
    };
    let session = session_ref.value().clone();
    drop(session_ref);

    if session.is_cancelled() {
        return Ok(text_response(StatusCode::GONE, "Session cancelled"));
    }

    let (total_len, content_type, probe_chunk) =
        match probe_session(&state.client, &session, &state.global_bytes).await {
            Ok(v) => v,
            Err(_) => {
                return Ok(text_response(StatusCode::BAD_GATEWAY, "Upstream probe failed"));
            }
        };

    if total_len == 0 {
        return Ok(text_response(StatusCode::BAD_GATEWAY, "Upstream content length is zero"));
    }

    let range_header = req.headers().get(RANGE).and_then(|v| v.to_str().ok());
    let (status, start, end) = if let Some(rh) = range_header {
        match parse_client_range(Some(rh), total_len) {
            Some((s, e)) => (StatusCode::PARTIAL_CONTENT, s, e),
            None => {
                let resp = Response::builder()
                    .status(StatusCode::RANGE_NOT_SATISFIABLE)
                    .header(CONTENT_RANGE, format!("bytes */{total_len}"))
                    .body(Empty::<Bytes>::new().boxed_unsync())
                    .unwrap_or_else(|_| text_response(StatusCode::RANGE_NOT_SATISFIABLE, "Range Not Satisfiable"));
                return Ok(resp);
            }
        }
    } else {
        (StatusCode::OK, 0, total_len - 1)
    };

    let content_len = end - start + 1;
    let safe_ct = HeaderValue::from_str(&content_type)
        .unwrap_or_else(|_| HeaderValue::from_static("application/octet-stream"));
    let mut builder = Response::builder()
        .status(status)
        .header(CONTENT_TYPE, safe_ct)
        .header(ACCEPT_RANGES, "bytes")
        .header(CONTENT_LENGTH, content_len.to_string());
    if status == StatusCode::PARTIAL_CONTENT {
        builder = builder.header(CONTENT_RANGE, format!("bytes {start}-{end}/{total_len}"));
    }

    if method == Method::HEAD {
        return Ok(builder
            .body(Empty::<Bytes>::new().boxed_unsync())
            .unwrap_or_else(|_| text_response(StatusCode::INTERNAL_SERVER_ERROR, "HEAD response error")));
    }

    let rx = spawn_sliding_stream(
        state.client.clone(),
        session,
        state.cache.clone(),
        state.global_bytes.clone(),
        start,
        end,
        probe_chunk,
    );

    let stream = futures_util::stream::unfold(rx, |mut r| async move {
        match r.recv().await {
            Some(Ok(bytes)) => Some((Ok::<Frame<Bytes>, Infallible>(Frame::data(bytes)), r)),
            _ => None,
        }
    });

    Ok(builder
        .body(StreamBody::new(stream).boxed_unsync())
        .unwrap_or_else(|_| text_response(StatusCode::INTERNAL_SERVER_ERROR, "Stream response error")))
}

async fn handle_iso_request(
    method: Method,
    iso_rest: &str,
    req: &Request<hyper::body::Incoming>,
    state: Arc<ServerState>,
) -> Response<UnsyncBoxBody<Bytes, Infallible>> {
    let sid = match iso_rest.split_once('/') {
        Some((id, _)) => id,
        None => iso_rest,
    };
    if sid.is_empty() {
        return text_response(StatusCode::BAD_REQUEST, "Invalid iso sid");
    }

    let Some(meta_ref) = state.iso_sessions.get(sid) else {
        return text_response(StatusCode::NOT_FOUND, "ISO session not found");
    };
    let meta = meta_ref.value().clone();
    drop(meta_ref);

    if meta.stream.is_cancelled() {
        return text_response(StatusCode::GONE, "ISO session cancelled");
    }

    let total_len = meta.total_length;
    if total_len == 0 {
        return text_response(StatusCode::BAD_GATEWAY, "ISO total length is zero");
    }

    let range_header = req.headers().get(RANGE).and_then(|v| v.to_str().ok());
    let (status, mut start, mut end) = if let Some(rh) = range_header {
        match parse_client_range(Some(rh), total_len) {
            Some((s, e)) => (StatusCode::PARTIAL_CONTENT, s, e),
            None => {
                return Response::builder()
                    .status(StatusCode::RANGE_NOT_SATISFIABLE)
                    .header(CONTENT_RANGE, format!("bytes */{total_len}"))
                    .body(Empty::<Bytes>::new().boxed_unsync())
                    .unwrap_or_else(|_| {
                        text_response(StatusCode::RANGE_NOT_SATISFIABLE, "Range Not Satisfiable")
                    });
            }
        }
    } else {
        (StatusCode::OK, 0, total_len - 1)
    };

    if status == StatusCode::PARTIAL_CONTENT && meta.is_bdmv && !meta.bdav192 && start > 0 {
        let pkt = M2TS_PACKET_SIZE as u64;
        start = start - (start % pkt);
        if end < start {
            end = (start.saturating_add(pkt).saturating_sub(1)).min(total_len - 1);
        }
    }

    let content_len = end.saturating_sub(start).saturating_add(1);
    let safe_ct = HeaderValue::from_str(&meta.mime_type)
        .unwrap_or_else(|_| HeaderValue::from_static("video/mp2t"));
    let mut builder = Response::builder()
        .status(status)
        .header(CONTENT_TYPE, safe_ct)
        .header(ACCEPT_RANGES, "bytes")
        .header(CONTENT_LENGTH, content_len.to_string());
    if status == StatusCode::PARTIAL_CONTENT {
        builder = builder.header(CONTENT_RANGE, format!("bytes {start}-{end}/{total_len}"));
    }

    if method == Method::HEAD {
        return builder
            .body(Empty::<Bytes>::new().boxed_unsync())
            .unwrap_or_else(|_| text_response(StatusCode::INTERNAL_SERVER_ERROR, "HEAD response error"));
    }

    let rx = spawn_iso_virtual_stream(
        state.client.clone(),
        meta,
        state.cache.clone(),
        state.global_bytes.clone(),
        start,
        end,
    );

    let stream = futures_util::stream::unfold(rx, |mut r| async move {
        match r.recv().await {
            Some(Ok(bytes)) => Some((Ok::<Frame<Bytes>, Infallible>(Frame::data(bytes)), r)),
            _ => None,
        }
    });

    builder
        .body(StreamBody::new(stream).boxed_unsync())
        .unwrap_or_else(|_| text_response(StatusCode::INTERNAL_SERVER_ERROR, "ISO stream error"))
}
