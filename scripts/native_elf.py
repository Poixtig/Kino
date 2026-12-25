"""Inspect ELF LOAD alignment and dynamic libc++ symbols without executing untrusted native libraries."""
import argparse
import json
from pathlib import Path
import struct
import zipfile

SHT_SYMTAB = 2
SHT_STRTAB = 3
SHT_DYNSYM = 11
STB_GLOBAL = 1
SHN_UNDEF = 0
LIBCPP_SYMBOL_PREFIXES = (
    '_ZNSt6__ndk1',
    '_ZNKSt6__ndk1',
    '_ZTVNSt6__ndk1',
    '_ZTINSt6__ndk1',
    '_ZTSNSt6__ndk1',
    '_ZTTNSt6__ndk1',
    '_ZThn',
    '__cxa_',
)


def inspect_elf(data):
    if len(data) < 16 or data[:4] != b'\x7fELF' or data[5] != 1:
        raise ValueError('Expected a little-endian ELF file')
    bits = data[4]
    if bits == 2:
        header = '<16sHHIQQQIHHHHHH'; program = '<IIQQQQQQ'
    elif bits == 1:
        header = '<16sHHIIIIIHHHHHH'; program = '<IIIIIIII'
    else:
        raise ValueError('Unsupported ELF class')
    if len(data) < struct.calcsize(header):
        raise ValueError('Truncated ELF header')
    fields = struct.unpack_from(header, data)
    phoff, phentsize, phnum = fields[5], fields[9], fields[10]
    if phnum == 0 or phnum == 0xffff or phentsize < struct.calcsize(program):
        raise ValueError('Invalid or extended ELF program table')
    if phoff + phentsize * phnum > len(data):
        raise ValueError('Truncated ELF program table')
    loads = []
    for i in range(phnum):
        p = struct.unpack_from(program, data, phoff + phentsize * i)
        if p[0] != 1:
            continue
        offset, vaddr, filesz, memsz, align = (p[2], p[3], p[5], p[6], p[7]) if bits == 2 else (p[1], p[2], p[4], p[5], p[7])
        if filesz > memsz or offset + filesz > len(data):
            raise ValueError('ELF segment outside file')
        valid = align >= 16384 and align & (align - 1) == 0 and offset % 16384 == vaddr % 16384
        loads.append({'offset': offset, 'vaddr': vaddr, 'align': align, 'compatible_16kb': valid})
    if not loads:
        raise ValueError('ELF has no LOAD segments')
    return {'bits': bits * 32, 'machine': fields[2], 'loads': loads,
            'compatible_16kb': all(p['compatible_16kb'] for p in loads)}


def _read_cstr(blob, offset):
    if offset < 0 or offset >= len(blob):
        return ''
    end = blob.find(b'\x00', offset)
    if end < 0:
        end = len(blob)
    return blob[offset:end].decode('utf-8', errors='replace')


def inspect_dynamic_symbols(data):
    """Return (defined_symbols, required_global_undef_symbols) from ELF .dynsym."""
    if len(data) < 64 or data[:4] != b'\x7fELF' or data[5] != 1:
        return set(), set()
    bits = data[4]
    if bits == 2:
        ehdr_fmt = '<16sHHIQQQIHHHHHH'
        shdr_fmt = '<IIQQQQIIQQ'
        sym_fmt = '<IBBHQQ'
    elif bits == 1:
        ehdr_fmt = '<16sHHIIIIIHHHHHH'
        shdr_fmt = '<IIIIIIIIII'
        sym_fmt = '<IIIBBH'
    else:
        return set(), set()

    fields = struct.unpack_from(ehdr_fmt, data)
    shoff, shentsize, shnum = fields[6], fields[11], fields[12]
    if shoff == 0 or shnum == 0 or shentsize < struct.calcsize(shdr_fmt):
        return set(), set()
    if shoff + shentsize * shnum > len(data):
        return set(), set()

    sections = []
    for i in range(shnum):
        sections.append(struct.unpack_from(shdr_fmt, data, shoff + shentsize * i))

    defined = set()
    required_undef = set()
    sym_size = struct.calcsize(sym_fmt)

    for sec in sections:
        sh_type = sec[1]
        if sh_type != SHT_DYNSYM:
            continue
        sh_offset, sh_size, sh_link, sh_entsize = sec[4], sec[5], sec[6], sec[9]
        if sh_link >= len(sections) or sh_entsize < sym_size:
            continue
        str_sec = sections[sh_link]
        if str_sec[1] != SHT_STRTAB:
            continue
        str_off, str_sz = str_sec[4], str_sec[5]
        if str_off + str_sz > len(data) or sh_offset + sh_size > len(data):
            continue
        strtab = data[str_off:str_off + str_sz]
        count = sh_size // sh_entsize
        for idx in range(count):
            entry = struct.unpack_from(sym_fmt, data, sh_offset + idx * sh_entsize)
            if bits == 2:
                st_name, st_info, _, st_shndx = entry[0], entry[1], entry[2], entry[3]
            else:
                st_name, st_info, st_shndx = entry[0], entry[3], entry[5]
            if st_name == 0:
                continue
            name = _read_cstr(strtab, st_name)
            if not name:
                continue
            bind = st_info >> 4
            if st_shndx != SHN_UNDEF:
                defined.add(name)
            elif bind == STB_GLOBAL:
                required_undef.add(name)
    return defined, required_undef


BIONIC_LIBC_CXA_SYMBOLS = frozenset((
    '__cxa_atexit',
    '__cxa_finalize',
    '__cxa_thread_atexit',
    '__cxa_thread_atexit_impl',
))


def _is_libcpp_symbol(name):
    if name in BIONIC_LIBC_CXA_SYMBOLS:
        return False
    return name.startswith(LIBCPP_SYMBOL_PREFIXES)


def missing_libcpp_symbols(abi_so_blobs, libcpp_bytes):
    """Check every .so in abi_so_blobs against libcpp_bytes; return {so_name: [missing_syms]}."""
    exported, _ = inspect_dynamic_symbols(libcpp_bytes)
    missing_map = {}
    for so_name, so_bytes in sorted(abi_so_blobs.items()):
        if so_name == 'libc++_shared.so' or not so_name.endswith('.so'):
            continue
        _, undefs = inspect_dynamic_symbols(so_bytes)
        cpp_reqs = [s for s in undefs if _is_libcpp_symbol(s)]
        if not cpp_reqs:
            continue
        missing = sorted(s for s in cpp_reqs if s not in exported)
        if missing:
            missing_map[so_name] = missing
    return missing_map


def inspect_apk(path):
    rows = []
    with zipfile.ZipFile(path) as archive:
        for item in archive.infolist():
            if not item.filename.startswith('lib/') or not item.filename.endswith('.so'):
                continue
            row = {'path': item.filename, **inspect_elf(archive.read(item))}
            # Compressed libraries are extracted by Android. Only stored entries
            # can be mmap'ed from the APK and require an aligned ZIP data offset.
            with open(path, 'rb') as stream:
                stream.seek(item.header_offset)
                local = stream.read(30)
            if len(local) != 30 or local[:4] != b'PK\x03\x04':
                raise ValueError('Invalid ZIP local header')
            name_size, extra_size = struct.unpack_from('<HH', local, 26)
            offset = item.header_offset + 30 + name_size + extra_size
            row['zip_compressed'] = item.compress_type != zipfile.ZIP_STORED
            row['zip_16kb_aligned'] = row['zip_compressed'] or offset % 16384 == 0
            rows.append(row)
    return rows


def verify_apk_libcpp_symbols(path):
    """Verify every ABI inside an APK satisfies all libc++_shared.so dynamic symbol imports."""
    by_abi = {}
    with zipfile.ZipFile(path) as archive:
        for item in archive.infolist():
            if not item.filename.startswith('lib/') or not item.filename.endswith('.so'):
                continue
            parts = item.filename.split('/')
            if len(parts) != 3:
                continue
            abi, so_name = parts[1], parts[2]
            by_abi.setdefault(abi, {})[so_name] = archive.read(item)
    errors = {}
    for abi, blobs in sorted(by_abi.items()):
        libcpp = blobs.get('libc++_shared.so')
        if not libcpp:
            continue
        missing = missing_libcpp_symbols(blobs, libcpp)
        if missing:
            errors[abi] = missing
    return errors


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('path', type=Path)
    parser.add_argument('--require-16kb', action='store_true')
    parser.add_argument('--verify-libcpp', action='store_true')
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    rows = inspect_apk(args.path) if zipfile.is_zipfile(args.path) else [{'path': args.path.name, **inspect_elf(args.path.read_bytes())}]
    report = json.dumps(rows, indent=2) + '\n'
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(report, encoding='utf-8')
    else:
        print(report)
    failures = [r['path'] for r in rows if r['bits'] == 64 and not (r['compatible_16kb'] and r.get('zip_16kb_aligned', True))]
    if args.require_16kb and not any(r['bits'] == 64 for r in rows):
        raise SystemExit('No 64-bit native libraries found; 16KB support cannot be verified')
    if args.require_16kb and failures:
        raise SystemExit('Non-16KB native libraries: ' + ', '.join(failures))
    if args.verify_libcpp and zipfile.is_zipfile(args.path):
        sym_errors = verify_apk_libcpp_symbols(args.path)
        if sym_errors:
            details = []
            for abi, so_map in sym_errors.items():
                for so_name, syms in so_map.items():
                    details.append(f'{abi}/{so_name}: {len(syms)} missing ({", ".join(syms[:4])})')
            raise SystemExit('Unresolved libc++_shared.so symbols: ' + '; '.join(details))


if __name__ == '__main__':
    main()
