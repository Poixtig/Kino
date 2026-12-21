// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.DialogInterface
import android.content.SharedPreferences
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.json.JSONObject

object NetdiskAccountIsolationChecks {
    private const val DRIVE = "quark"
    private const val STORAGE_KEY = "$DRIVE\ncookie"

    private fun requireCheck(ok: Boolean, message: String) {
        if (!ok) throw AssertionError(message)
    }

    private class Interleave {
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)

        fun pause() {
            started.countDown()
            try {
                if (!resume.await(10, TimeUnit.SECONDS)) {
                    throw AssertionError("worker could not resume")
                }
            } catch (error: InterruptedException) {
                throw AssertionError(error)
            }
        }

        @Throws(Exception::class)
        fun runDuring(worker: Runnable, action: Runnable) {
            val task = FutureTask<Void>(worker, null)
            Thread(task, "controlled-account-worker").start()
            try {
                requireCheck(
                    started.await(10, TimeUnit.SECONDS),
                    "worker reached the expected I/O boundary",
                )
                action.run()
            } finally {
                resume.countDown()
            }
            task.get(10, TimeUnit.SECONDS)
        }
    }

    private fun confirmAndShare(a: MainActivity) {
        NetdiskCookieSync.confirmSyncAllSources(a)
        AppDialog.positive.onClick(null, -1)
    }

    @Throws(Exception::class)
    private fun checkConcurrentWrites(a: MainActivity, site: Cms.Site) {
        val diskLogin = "__pus=fixture-race-disk"
        val directLogin = "__pus=fixture-race-interactive"
        val pan: Path =
            Files.createDirectories(
                android.os.Environment.getExternalStorageDirectory()
                    .toPath()
                    .resolve("DuoDuo"),
            )
                .resolve(".quark")
        val data =
            JSONObject()
                .put("user", JSONObject().put("cookie", diskLogin))
                .toString()
                .toByteArray(StandardCharsets.UTF_8)
        for (clear in booleanArrayOf(false, true)) {
            NetdiskCookieSync.purgeDriveCredentialsEverywhere(a, DRIVE, null)
            Files.write(pan, data)
            a.center = site
            a.configEngine.verified = true
            a.loggedDrives.add(DRIVE)
            val race = Interleave()
            race.runDuring(
                Runnable {
                    android.os.Environment.beforeExternalRoot.set(Runnable { race.pause() })
                    confirmAndShare(a)
                },
                Runnable {
                    if (clear) {
                        NetdiskCookieSync.clearDriveFromVault(a, DRIVE)
                    } else {
                        requireCheck(
                            NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, directLogin),
                            "interactive save",
                        )
                    }
                },
            )
            val expected: String? = if (clear) null else directLogin
            a.loggedDrives.clear()
            a.center = null
            requireCheck(
                !NetdiskCookieSync.approvedCredentials(a, a.config, site).containsKey(DRIVE),
                "confirmation before a concurrent legacy recovery cannot grant the replacement",
            )
            val copyAfterRecovery = a.filesDir.toPath().resolve("TV/quark.txt")
            requireCheck(
                !Files.exists(copyAfterRecovery) ||
                    directLogin != String(Files.readAllBytes(copyAfterRecovery), StandardCharsets.UTF_8),
                "replacement is not copied during the old recovery confirmation",
            )
            requireCheck(
                expected == NetdiskCookieSync.readVaultMap(a)[DRIVE],
                "delayed legacy restore respects newer interactive save or clear",
            )
            confirmAndShare(a)
            requireCheck(
                expected == NetdiskCookieSync.approvedCredentials(a, a.config, site)[DRIVE],
                "subsequent grant matches the winning account",
            )
        }
        val copy =
            Files.createDirectories(a.filesDir.toPath().resolve("TV"))
                .resolve("quark.txt")
        Files.write(copy, diskLogin.toByteArray(StandardCharsets.UTF_8))
        Files.setLastModifiedTime(copy, FileTime.fromMillis(System.currentTimeMillis() + 120000))
        val originalExt = site.ext
        for (duringMirror in booleanArrayOf(false, true)) {
            val race = Interleave()
            if (duringMirror) {
                requireCheck(
                    NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, diskLogin),
                    "fresh fixture A",
                )
            }
            site.ext =
                object : Any() {
                    override fun toString(): String {
                        if ("controlled-account-worker" == Thread.currentThread().name) {
                            if (duringMirror) {
                                android.content.Context.beforeFilesDir.set(Runnable { race.pause() })
                            } else {
                                race.pause()
                            }
                        }
                        return originalExt.toString()
                    }
                }
            try {
                race.runDuring(
                    Runnable { confirmAndShare(a) },
                    Runnable {
                        requireCheck(
                            NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, directLogin),
                            "interactive save proceeds while background work is held",
                        )
                    },
                )
            } finally {
                site.ext = originalExt
            }
            requireCheck(
                directLogin == NetdiskCookieSync.readVaultMap(a)[DRIVE],
                "vault retains newer interactive login",
            )
            requireCheck(
                !NetdiskCookieSync.approvedCredentials(a, a.config, site).containsKey(DRIVE),
                "an earlier sync cannot grant the newer login without another confirmation",
            )
            requireCheck(
                diskLogin == String(Files.readAllBytes(copy), StandardCharsets.UTF_8),
                "a later login is not copied by an older confirmation",
            )
            Files.setLastModifiedTime(copy, FileTime.fromMillis(System.currentTimeMillis() + 120000))
            confirmAndShare(a)
            requireCheck(
                directLogin == NetdiskCookieSync.approvedCredentials(a, a.config, site)[DRIVE] &&
                    directLogin == String(Files.readAllBytes(copy), StandardCharsets.UTF_8),
                "authorized grant, vault and physical copy agree after a concurrent change",
            )
        }
        requireCheck(
            NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, diskLogin) &&
                NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, directLogin) &&
                !NetdiskCookieSync.approvedCredentials(a, a.config, site).containsKey(DRIVE),
            "returning to an earlier account cannot resurrect its revoked grant",
        )
        println("PASS: concurrent legacy restore, interactive save, clear and authorized file mirror")
    }

    @Throws(Exception::class)
    private fun checkQueuedConsent(a: MainActivity, site: Cms.Site) {
        val accountA = "__pus=fixture-queued-A"
        val accountB = "__pus=fixture-queued-B"
        requireCheck(
            NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, accountA),
            "save queued fixture A",
        )
        val queue = ArrayList<Runnable>()
        a.worker = Executor { task -> queue.add(task) }
        confirmAndShare(a)
        requireCheck(
            NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, accountB),
            "save B after click",
        )
        a.worker = Executor { task -> task.run() }
        queue.removeAt(0).run()
        val file = a.filesDir.toPath().resolve("TV/quark.txt")
        requireCheck(
            accountB == NetdiskCookieSync.readVaultMap(a)[DRIVE] &&
                !NetdiskCookieSync.approvedCredentials(a, a.config, site).containsKey(DRIVE) &&
                accountB != String(Files.readAllBytes(file), StandardCharsets.UTF_8),
            "pre-save queued confirmation cannot share B from the vault or physical copies",
        )
        requireCheck(
            NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, accountA),
            "start out-of-order confirmation",
        )
        requireCheck(
            NetdiskCookieSync.saveDirectDriveCredential(a, "uc", "__pus=fixture-queued-uc"),
            "second stable drive",
        )
        a.worker = Executor { task -> queue.add(task) }
        confirmAndShare(a)
        requireCheck(
            NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, accountB),
            "replace with B again",
        )
        confirmAndShare(a)
        a.worker = Executor { task -> task.run() }
        queue.removeAt(1).run() // The newer confirmation runs first.
        queue.removeAt(0).run()
        requireCheck(
            accountB == NetdiskCookieSync.approvedCredentials(a, a.config, site)[DRIVE] &&
                accountB == String(Files.readAllBytes(file), StandardCharsets.UTF_8),
            "late older confirmation cannot revoke or replace a newer valid grant",
        )
        println("PASS: sharing is bound to the confirm click across queued work and recovery")
    }

    private fun site(id: String, pointer: String): Cms.Site {
        val s = Cms.Site()
        s.key = id
        s.name = id
        s.api = "file:///$id.js"
        s.ext = pointer
        return s
    }

    @Throws(Exception::class)
    private fun storage(a: MainActivity, site: Cms.Site): SharedPreferences {
        val hash = StringBuilder()
        val bytes =
            MessageDigest.getInstance("SHA-256")
                .digest(site.key.toByteArray(StandardCharsets.UTF_8))
        for (b in bytes) {
            hash.append(String.format(Locale.ROOT, "%02x", b.toInt() and 255))
        }
        return a.getSharedPreferences("js-source-$hash", 0)
    }

    @Throws(Exception::class)
    private fun checkQrToPlayback(a: MainActivity, source: Cms.Site) {
        val folder =
            Files.createDirectories(
                android.os.Environment.getExternalStorageDirectory()
                    .toPath()
                    .resolve("DuoDuo"),
            )
        val baseline = HashSet(NetdiskCookieSync.qrLoginRecords(a, "baidu", true).keys)
        Files.write(
            folder.resolve(".quark"),
            "{\"user\":{\"cookie\":\"__pus=fixture-only\"}}".toByteArray(StandardCharsets.UTF_8),
        )
        Files.write(
            folder.resolve(".baidu"),
            "{\"user\":{\"cookies\":{\"BDUSS\":\"fixture-only\"}}}".toByteArray(StandardCharsets.UTF_8),
        )
        requireCheck(
            NetdiskCookieSync.newQrLogin(baseline, NetdiskCookieSync.qrLoginRecords(a, "baidu", true))
                .isEmpty(),
            "unrelated drive and incomplete login cannot confirm this QR",
        )
        val entry =
            "{\"user\":{\"cookies\":{\"BDUSS\":\"fixture-only\",\"STOKEN\":\"fixture-session\"}}}"
        Files.write(folder.resolve(".baidu"), entry.toByteArray(StandardCharsets.UTF_8))
        requireCheck(
            NetdiskCookieSync.newQrLogin(baseline, NetdiskCookieSync.qrLoginRecords(a, "baidu", false))
                .isEmpty(),
            "unverified plugin cannot read the external Pan account",
        )
        val after = NetdiskCookieSync.qrLoginRecords(a, "baidu", true)
        val login = NetdiskCookieSync.newQrLogin(baseline, after)
        requireCheck(
            login.contains("BDUSS=fixture-only") && login.contains("STOKEN=fixture-session"),
            "specific Pan login is translated to a playback cookie header",
        )
        Files.setLastModifiedTime(
            folder.resolve(".baidu"),
            FileTime.fromMillis(System.currentTimeMillis() + 10000),
        )
        requireCheck(
            NetdiskCookieSync.newQrLogin(after.keys, NetdiskCookieSync.qrLoginRecords(a, "baidu", true))
                .isEmpty(),
            "a general refresh without a changed account cannot signal success",
        )
        requireCheck(NetdiskCookieSync.saveDirectDriveCredential(a, "baidu", login), "QR login stored")
        requireCheck(
            !NetdiskCookieSync.approvedCredentials(a, a.config, source).containsKey("baidu"),
            "QR does not grant a source",
        )
        NetdiskCookieSync.confirmSyncAllSources(a)
        AppDialog.positive.onClick(null, -1)
        val granted = NetdiskCookieSync.approvedCredentials(a, a.config, source)
        requireCheck(
            login == granted["baidu"],
            "only a confirmed sync grants the playback source this login",
        )
        val ptr = (NetdiskCookieSync.panFileExt(a, "", granted) as JSONObject).getString("baidu")
        requireCheck(
            ptr.endsWith("/file/TV/baidu.txt") &&
                login ==
                String(
                    Files.readAllBytes(a.filesDir.toPath().resolve("TV/baidu.txt")),
                    StandardCharsets.UTF_8,
                ),
            "playback reads the saved account",
        )

        // An upgrade can start cold after the previous version already scanned a provider.
        a.center = source
        a.loggedDrives.add("quark")
        NetdiskCookieSync.purgeDriveCredentialsEverywhere(a, "quark", null)
        Files.write(
            folder.resolve(".quark"),
            "{\"user\":{\"cookie\":\"__pus=fixture-existing\"}}".toByteArray(StandardCharsets.UTF_8),
        )
        NetdiskCookieSync.confirmSyncAllSources(a)
        AppDialog.positive.onClick(null, -1)
        requireCheck(
            !NetdiskCookieSync.approvedCredentials(a, a.config, source).containsKey("quark"),
            "a non-matching config-center jar cannot restore an old Pan account",
        )
        a.configEngine.verified = true
        NetdiskCookieSync.confirmSyncAllSources(a)
        AppDialog.positive.onClick(null, -1)
        requireCheck(
            "__pus=fixture-existing" == NetdiskCookieSync.approvedCredentials(a, a.config, source)["quark"],
            "confirmed sync restores previously scanned scoped provider from the verified center",
        )
        a.center = null
        a.loggedDrives.clear()
        val profile = a.filesDir.toPath().resolve("TV/.uc_user.pg")
        Files.write(
            profile,
            "{\"cookie\":\"__pus=fixture-uc\",\"avatar\":\"https://fixture.invalid/avatar\"}"
                .toByteArray(StandardCharsets.UTF_8),
        )
        requireCheck(
            "__pus=fixture-uc" ==
                NetdiskCookieSync.harvestDirectorySet(
                    Collections.singletonList(profile.parent.toFile()),
                    null,
                )["uc"] && Files.isRegularFile(profile),
            "valid provider profile with an avatar URL is retained",
        )
    }

    @Throws(Exception::class)
    private fun checkProviderMatrix(a: MainActivity, site: Cms.Site) {
        val drives = arrayOf("quark", "uc", "ali", "baidu", "115", "pikpak", "thunder", "189", "139", "123")
        val values = LinkedHashMap<String, String>()
        val sheet = JSONObject()
        val dir = a.filesDir.toPath().resolve("TV")
        val json = dir.resolve("pan_config.json")
        for (drive in drives) {
            val field = if (drive == "ali") "token" else "cookie"
            var value = "$drive-fixture-login-value"
            if (drive == "quark" || drive == "uc") value = "__pus=$value"
            if (drive == "baidu") value = "BDUSS=fixture-drive; STOKEN=fixture-session"
            if (drive == "thunder" || drive == "189" || drive == "123") {
                value = JSONObject().put("username", drive).put("password", "fixture-only").toString()
            }
            values[drive] = value
            sheet.put(
                drive,
                JSONObject().put("user", JSONObject().put(field, "").put("mode", "keep")),
            )
        }
        Files.write(json, sheet.toString().toByteArray(StandardCharsets.UTF_8))
        for (drive in drives) {
            requireCheck(
                NetdiskCookieSync.saveDirectDriveCredential(a, drive, values[drive]!!),
                "save $drive",
            )
        }
        NetdiskCookieSync.confirmSyncAllSources(a)
        AppDialog.positive.onClick(null, -1)
        val approved = NetdiskCookieSync.approvedCredentials(a, a.config, site)
        val pan =
            NetdiskCookieSync.panFileExt(
                a,
                JSONObject().put("site", "fixture"),
                approved,
            ) as JSONObject
        val files =
            arrayOf(
                arrayOf("quark", "quark"),
                arrayOf("uc", "uc"),
                arrayOf("baidu", "baidu"),
                arrayOf("xunlei", "thunder"),
                arrayOf("tianyi", "189"),
                arrayOf("p123", "123"),
            )
        for (row in files) {
            requireCheck(
                pan.getString(row[0]) == "http://127.0.0.1:45678/file/TV/${row[1]}.txt",
                "Pan file ${row[0]}",
            )
        }
        for (drive in drives) {
            val field = if (drive == "ali") "token" else "cookie"
            requireCheck(values[drive] == approved[drive], "grant $drive")
            requireCheck(
                values[drive] == NetdiskCookieSync.readScriptCredential(approved, "$drive:$field", ':', ""),
                "script $drive",
            )
            var saved = JSONObject(String(Files.readAllBytes(json), StandardCharsets.UTF_8))
            requireCheck(
                values[drive] == saved.getJSONObject(drive).getJSONObject("user").getString(field),
                "sync $drive",
            )
            NetdiskCookieSync.purgeDriveCredentialsEverywhere(a, drive, null)
            saved = JSONObject(String(Files.readAllBytes(json), StandardCharsets.UTF_8))
            val user = saved.getJSONObject(drive).getJSONObject("user")
            requireCheck(
                "" == user.getString(field) && "keep" == user.getString("mode"),
                "selective logout $drive",
            )
            requireCheck(
                !NetdiskCookieSync.harvestDirectorySet(Collections.singletonList(dir.toFile()), null)
                    .containsKey(drive),
                "logout survives re-import $drive",
            )
            println("PASS: grant, synchronize, script read, logout and re-import: $drive")
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun main(args: Array<String>) {
        val a = MainActivity()
        val accountA = "__puus=isolated-fixture-A"
        val accountB = "__puus=isolated-fixture-B"
        val one = site("subscription-a", "https://fixture-a.invalid/tokenm.json")
        val two = site("subscription-b", "https://fixture-b.invalid/tokenm.json")
        a.config.sites.add(one)
        a.config.sites.add(two)
        val prefsA = storage(a, one)
        val prefsB = storage(a, two)
        prefsA.edit().putString(STORAGE_KEY, accountA).apply()
        prefsB.edit().putString(STORAGE_KEY, accountB).apply()
        val diskA = Files.createDirectories(a.filesDir.toPath().resolve("TV")).resolve("quark.txt")
        Files.write(diskA, accountA.toByteArray(StandardCharsets.UTF_8))

        if (args.isNotEmpty() && "original" == args[0]) {
            val sync =
                NetdiskCookieSync::class.java.getDeclaredMethod(
                    "syncAllSources",
                    android.content.Context::class.java,
                    Cms.Config::class.java,
                )
            sync.isAccessible = true
            sync.invoke(null, a, a.config)
            requireCheck(
                accountA == prefsB.getString(STORAGE_KEY, ""),
                "original routine did not reproduce the distinct-login overwrite",
            )
            println("REPRODUCED: original automatic writer replaces source B's login")
            return
        }

        Files.write(diskA, accountB.toByteArray(StandardCharsets.UTF_8))
        Files.setLastModifiedTime(diskA, FileTime.fromMillis(1000))

        val confirm =
            NetdiskCookieSync::class.java.getDeclaredMethod(
                "confirmSyncAllSources",
                MainActivity::class.java,
            )
        val originalPointer = two.ext as String
        requireCheck(
            NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, accountA),
            "save manual login",
        )
        confirm.invoke(null, a)
        requireCheck(AppDialog.defaultFocus == DialogInterface.BUTTON_NEGATIVE, "cancel is default")
        requireCheck(AppDialog.negative == null, "cancel performs no action")
        requireCheck(accountA == prefsA.getString(STORAGE_KEY, ""), "source A retains A")
        requireCheck(
            accountB == prefsB.getString(STORAGE_KEY, ""),
            "source B retains B before consent",
        )
        requireCheck(originalPointer == two.ext, "source B credential pointer stays unchanged")
        requireCheck(
            accountB == String(Files.readAllBytes(diskA), StandardCharsets.UTF_8),
            "source credential file stays unchanged before consent",
        )

        val savedConfig = a.config
        a.config = Cms.Config()
        AppDialog.positive.onClick(null, -1)
        a.config = savedConfig
        requireCheck(
            accountB == prefsB.getString(STORAGE_KEY, ""),
            "stale confirmation cannot share",
        )

        confirm.invoke(null, a)
        AppDialog.positive.onClick(null, -1)
        requireCheck(accountA == prefsA.getString(STORAGE_KEY, ""), "source A stays A")
        requireCheck(
            accountA == prefsB.getString(STORAGE_KEY, ""),
            "explicit confirmation shares A",
        )
        val sharedConfig = diskA.resolveSibling("pan_config.json")
        Files.write(
            sharedConfig,
            "{\"quark\":{\"ck\":\"expired\",\"mode\":\"native\"},\"note\":\"keep\"}"
                .toByteArray(StandardCharsets.UTF_8),
        )
        confirm.invoke(null, a)
        AppDialog.positive.onClick(null, -1)
        val saved = JSONObject(String(Files.readAllBytes(sharedConfig), StandardCharsets.UTF_8))
        requireCheck(
            accountA == saved.getJSONObject("quark").getString("ck"),
            "unified configuration retains its nested provider schema",
        )
        requireCheck(
            "native" == saved.getJSONObject("quark").getString("mode") &&
                "keep" == saved.getString("note"),
            "provider configuration options are preserved",
        )
        requireCheck(originalPointer == two.ext, "sharing keeps the imported source definition clean")
        requireCheck(
            NetdiskCookieSync.approvedExt(a, a.config, two).toString() ==
                "http://127.0.0.1:45678/file/TV/tokenm.json",
            "confirmed credentials resolve through the current proxy after engine reload",
        )
        requireCheck(
            NetdiskCookieSync.readScriptCredential(
                NetdiskCookieSync.approvedCredentials(a, a.config, two),
                "夸父网盘:ck",
                ':',
                "",
            ) == accountA,
            "a not-yet-created WebView alias reads the shared login",
        )
        val reloaded = Cms.Config()
        val reloadedTwo = site(two.key, originalPointer)
        reloaded.sites.add(reloadedTwo)
        requireCheck(
            NetdiskCookieSync.approvedCredentials(a, reloaded, reloadedTwo)[DRIVE] == accountA,
            "consent survives loading the same source configuration",
        )
        reloadedTwo.jar = "replacement-fixture.jar"
        requireCheck(
            NetdiskCookieSync.approvedCredentials(a, reloaded, reloadedTwo).isEmpty(),
            "a replacement plugin needs explicit consent",
        )
        requireCheck(
            NetdiskCookieSync.approvedCredentials(a, reloaded, site("new-site", originalPointer))
                .isEmpty(),
            "a newly added source needs explicit consent",
        )

        val shared = NetdiskCookieSync.approvedCredentials(a, a.config, two)
        val sourceExt =
            "{\"pan\":{\"夸父\":{\"CK\":\"expired-login-fixture\"," +
                "\"authEndpoint\":\"https://fixture-b.invalid/qr\"},\"优汐\":{\"cookie\":null}}}"
        val nested =
            JSONObject(NetdiskCookieSync.enrichExtJson(sourceExt, "线路", "csp_MultiPan", shared))
                .getJSONObject("pan")
        requireCheck(
            accountA == nested.getJSONObject("夸父").getString("CK"),
            "confirmed share fills the existing localized nested cookie field",
        )
        requireCheck(
            nested.getJSONObject("优汐").isNull("cookie"),
            "a different provider stays isolated",
        )
        requireCheck(
            nested.getJSONObject("夸父").optString("authEndpoint").endsWith("/qr"),
            "unrelated endpoint stays intact",
        )

        NetdiskCookieSync.saveDirectDriveCredential(a, DRIVE, accountB)
        requireCheck(
            NetdiskCookieSync.approvedCredentials(a, a.config, two).isEmpty(),
            "a new vault login requires explicit confirmation before sharing",
        )
        checkQrToPlayback(a, two)
        checkProviderMatrix(a, two)
        checkConcurrentWrites(a, two)
        checkQueuedConsent(a, two)
        println("PASS: two source accounts are separate until confirmed sharing")
    }
}
