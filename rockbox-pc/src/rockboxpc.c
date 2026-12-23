/* RockboxPC: runs the Rockbox simulator straight from an iPod's drive.
 *
 * The iPod stays the master copy and its .rockbox folder is never written to.
 *  - Music, playlists and everything else outside .rockbox: used on the iPod.
 *  - Skins, fonts, settings, database: read from the iPod.
 *  - Codecs and plugins: the iPod's are ARM code, so PC builds packed inside
 *    the exe are used instead.
 *  - Anything Rockbox changes in .rockbox: kept in a folder on the PC. Settings,
 *    resume point and database changes are dropped again as soon as the iPod
 *    has newer ones.
 *
 * GPL v2 or later, like the rest of Rockbox. */
#define WIN32_LEAN_AND_MEAN
#define UNICODE
#include <windows.h>
#include <shlobj.h>
#include <zlib.h>
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <wchar.h>
#include "rockboxpc.h"

#define PATHLEN     1024
#define RBDIR       L".rockbox"
#define PAYLOAD_ID  100
#define TITLE       L"RockboxPC"

extern const char *sim_root_dir;

static wchar_t root[PATHLEN];       /* iPod drive, no trailing slash */
static wchar_t home[PATHLEN];       /* %LOCALAPPDATA%\RockboxPC */
static wchar_t overlay[PATHLEN];    /* PC's changes to .rockbox */
static wchar_t payload[PATHLEN];    /* PC codecs and plugins */
static char root_utf8[PATHLEN];
static bool active;

/** helpers **/

static void die(const wchar_t *text)
{
    MessageBoxW(NULL, text, TITLE, MB_OK | MB_ICONERROR | MB_SETFOREGROUND);
    ExitProcess(1);
}

static void towide(wchar_t *out, const char *in)
{
    if (!MultiByteToWideChar(CP_UTF8, 0, in, -1, out, PATHLEN))
        out[0] = 0;
    for (; *out; out++)
        if (*out == '/')
            *out = '\\';
}

static bool is_file(const wchar_t *p)
{
    DWORD a = GetFileAttributesW(p);
    return a != INVALID_FILE_ATTRIBUTES && !(a & FILE_ATTRIBUTE_DIRECTORY);
}

static bool is_dir(const wchar_t *p)
{
    DWORD a = GetFileAttributesW(p);
    return a != INVALID_FILE_ATTRIBUTES && (a & FILE_ATTRIBUTE_DIRECTORY);
}

/* Creates every folder that leads up to the last backslash */
static void make_parents(const wchar_t *path)
{
    wchar_t tmp[PATHLEN];
    snwprintf(tmp, PATHLEN, L"%ls", path);
    for (wchar_t *p = tmp + 3; *p; p++)
    {
        if (*p == '\\')
        {
            *p = 0;
            CreateDirectoryW(tmp, NULL);
            *p = '\\';
        }
    }
}

/** the iPod's .rockbox and the PC's changes to it **/

struct loc
{
    wchar_t rel[PATHLEN];    /* below .rockbox, no leading slash */
    wchar_t ipod[PATHLEN];
    wchar_t pc[PATHLEN];
    wchar_t gone[PATHLEN];   /* marker: deleted on the PC, ignore the iPod's */
    wchar_t pack[PATHLEN];
};

/* True if ospath is inside .rockbox on the iPod */
static bool locate(const char *ospath, struct loc *l)
{
    if (!active)
        return false;

    wchar_t w[PATHLEN], norm[PATHLEN];
    towide(w, ospath);

    /* Fold repeated slashes, but keep the \\ that starts a network path */
    size_t n = 0;
    for (size_t i = 0; w[i]; i++)
        if (w[i] != '\\' || i < 2 || w[i - 1] != '\\')
            norm[n++] = w[i];
    while (n > 3 && norm[n - 1] == '\\')
        n--;
    norm[n] = 0;

    size_t rl = wcslen(root);
    if (n <= rl || _wcsnicmp(norm, root, rl) || norm[rl] != '\\')
        return false;
    const wchar_t *r = norm + rl + 1;
    size_t bl = wcslen(RBDIR);
    if (_wcsnicmp(r, RBDIR, bl) || (r[bl] && r[bl] != '\\'))
        return false;
    r += bl;
    if (*r)
        r++;

    const wchar_t *sl = *r ? L"\\" : L"";
    snwprintf(l->rel, PATHLEN, L"%ls", r);
    snwprintf(l->ipod, PATHLEN, L"%ls", norm);
    snwprintf(l->pc, PATHLEN, L"%ls%ls%ls", overlay, sl, r);
    snwprintf(l->gone, PATHLEN, L"%ls%ls%ls.rbpc-gone", overlay, sl, r);
    snwprintf(l->pack, PATHLEN, L"%ls%ls%ls", payload, sl, r);
    return true;
}

static bool is_code(const wchar_t *rel)
{
    const wchar_t *e = wcsrchr(rel, '.');
    return e && (!_wcsicmp(e, L".rock") || !_wcsicmp(e, L".codec") ||
                 !_wcsicmp(e, L".ovl"));
}

/* The file Rockbox should see, or NULL if there is none */
static const wchar_t * current_file(const struct loc *l)
{
    if (is_code(l->rel))
        return l->pack; /* never the iPod's own, which can't run here */
    if (is_file(l->pc))
        return l->pc;
    if (is_file(l->gone))
        return NULL;
    if (is_file(l->ipod))
        return l->ipod;
    if (is_file(l->pack))
        return l->pack;
    return NULL;
}

static void mark_gone(const struct loc *l)
{
    if (!is_file(l->ipod) && !is_file(l->pack))
        return;
    make_parents(l->gone);
    HANDLE h = CreateFileW(l->gone, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, 0, NULL);
    if (h != INVALID_HANDLE_VALUE)
        CloseHandle(h);
}

static bool copy_file(const wchar_t *from, const wchar_t *to)
{
    if (!CopyFileW(from, to, FALSE))
        return false;
    SetFileAttributesW(to, FILE_ATTRIBUTE_NORMAL);
    return true;
}

void rbpc_redirect(char *ospath, size_t bufsize, enum rbpc_intent intent)
{
    struct loc l;
    if (!locate(ospath, &l))
        return;

    const wchar_t *use = NULL;
    if (intent == RBPC_DIR)
        use = is_dir(l.ipod) ? l.ipod : is_dir(l.pc) ? l.pc : l.pack;
    else
    {
        use = current_file(&l);
        if (intent == RBPC_READ)
        {
            if (!use)
                use = is_dir(l.ipod) ? l.ipod : l.pc;
        }
        else
        {
            make_parents(l.pc);
            if (intent == RBPC_WRITE && use && use != l.pc)
                copy_file(use, l.pc);
            use = l.pc;
        }
    }

    WideCharToMultiByte(CP_UTF8, 0, use, -1, ospath, bufsize, NULL, NULL);
}

bool rbpc_remove(const char *ospath, int *rc)
{
    struct loc l;
    if (!locate(ospath, &l))
        return false;
    if (!current_file(&l))
    {
        errno = ENOENT;
        *rc = -1;
        return true;
    }
    *rc = 0;
    if (is_file(l.pc) && !DeleteFileW(l.pc))
    {
        errno = EACCES;
        *rc = -1;
    }
    else
        mark_gone(&l);
    return true;
}

bool rbpc_rename(const char *osold, const char *osnew, int *rc)
{
    struct loc o, n;
    wchar_t from[PATHLEN], to[PATHLEN];
    bool oin = locate(osold, &o), nin = locate(osnew, &n);
    if (!oin && !nin)
        return false;

    towide(from, osold);
    towide(to, osnew);
    if (oin)
    {
        const wchar_t *cur = current_file(&o);
        snwprintf(from, PATHLEN, L"%ls", cur ? cur : o.pc);
    }
    if (nin)
    {
        snwprintf(to, PATHLEN, L"%ls", n.pc);
        make_parents(to);
    }

    bool ok;
    if (oin && _wcsicmp(from, o.pc))
        ok = copy_file(from, to); /* the original is read-only for us */
    else
        ok = MoveFileExW(from, to, MOVEFILE_REPLACE_EXISTING | MOVEFILE_COPY_ALLOWED);

    if (ok && oin)
        mark_gone(&o);
    if (!ok)
        errno = GetLastError() == ERROR_FILE_NOT_FOUND ? ENOENT : EIO;
    *rc = ok ? 0 : -1;
    return true;
}

bool rbpc_mkdir(const char *ospath, int *rc)
{
    struct loc l;
    if (!locate(ospath, &l))
        return false;
    if (is_dir(l.ipod) || is_dir(l.pc))
    {
        errno = EEXIST;
        *rc = -1;
        return true;
    }
    make_parents(l.pc);
    *rc = CreateDirectoryW(l.pc, NULL) ? 0 : -1;
    if (*rc)
        errno = EIO;
    return true;
}

bool rbpc_rmdir(const char *ospath, int *rc)
{
    struct loc l;
    if (!locate(ospath, &l))
        return false;
    *rc = RemoveDirectoryW(l.pc) ? 0 : -1;
    if (*rc)
        errno = ENOENT;
    return true;
}

FILE * rbpc_home_file(const char *name, const char *mode)
{
    wchar_t p[PATHLEN], m[8];
    snwprintf(p, PATHLEN, name ? L"%ls\\%hs" : L"%ls\\skins\\skins.txt",
              name ? home : payload, name);
    snwprintf(m, 8, L"%hs", mode);
    return _wfopen(p, m);
}

/** start-up **/

static bool has_rockbox(const wchar_t *dir)
{
    wchar_t p[PATHLEN];
    snwprintf(p, PATHLEN, L"%ls\\" RBDIR L"\\rockbox-info.txt", dir);
    return is_file(p);
}

static void find_ipod(const char *override)
{
    if (override)
    {
        towide(root, override);
        size_t n = wcslen(root);
        while (n && root[n - 1] == '\\')
            root[--n] = 0;
        if (has_rockbox(root))
            return;
        die(L"There's no Rockbox in the folder given with --root.");
    }

    /* The folder the exe is in, then the folders above it */
    GetModuleFileNameW(NULL, root, PATHLEN);
    wchar_t *p;
    while ((p = wcsrchr(root, '\\')) != NULL)
    {
        *p = 0;
        if (has_rockbox(root))
            return;
    }

    /* Then every other drive. No "insert a disk" pop-ups from card readers. */
    SetErrorMode(SEM_FAILCRITICALERRORS);
    DWORD drives = GetLogicalDrives();
    for (int i = 2; i < 26; i++)
    {
        if (!(drives & (1u << i)))
            continue;
        snwprintf(root, PATHLEN, L"%lc:", (wint_t)('A' + i));
        if (has_rockbox(root))
            return;
    }
    die(L"Rockbox wasn't found.\n\nCopy RockboxPC.exe to the iPod's drive (next to "
        L"its Music folder), or plug the iPod in, wait until its drive shows up, "
        L"and start RockboxPC again.");
}

static uint32_t rd32(const uint8_t *p)
{
    return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24;
}

/* Payload: u32 unpacked size, u32 crc, zlib data.
 * Unpacked: repeated { u32 name length, u32 size, name (UTF-8), data } */
static void unpack(void)
{
    HRSRC rs = FindResourceW(NULL, MAKEINTRESOURCEW(PAYLOAD_ID), (LPCWSTR)RT_RCDATA);
    if (!rs)
        die(L"This copy of RockboxPC.exe is incomplete. Copy it to the iPod again.");
    const uint8_t *src = LockResource(LoadResource(NULL, rs));
    uint32_t packed = SizeofResource(NULL, rs), size = rd32(src), crc = rd32(src + 4);

    snwprintf(payload, PATHLEN, L"%ls\\pc-%08x", home, crc);
    wchar_t done[PATHLEN];
    snwprintf(done, PATHLEN, L"%ls\\complete", payload);
    if (is_file(done))
        return;

    uint8_t *buf = malloc(size);
    uLongf outlen = size;
    if (!buf || uncompress(buf, &outlen, src + 8, packed - 8) != Z_OK ||
        outlen != size || crc32(0, buf, size) != crc)
        die(L"This copy of RockboxPC.exe is damaged. Copy it to the iPod again.");

    for (uint32_t pos = 0; pos + 8 <= size; )
    {
        uint32_t nl = rd32(buf + pos), len = rd32(buf + pos + 4);
        char name[512];
        wchar_t wname[PATHLEN], out[PATHLEN];
        pos += 8;
        if (nl >= sizeof (name) || nl > size - pos || len > size - pos - nl)
            die(L"This copy of RockboxPC.exe is damaged. Copy it to the iPod again.");
        memcpy(name, buf + pos, nl);
        name[nl] = 0;
        pos += nl;
        towide(wname, name);
        snwprintf(out, PATHLEN, L"%ls\\%ls", payload, wname);
        make_parents(out);

        DWORD wr = 0;
        HANDLE h = CreateFileW(out, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, 0, NULL);
        if (h == INVALID_HANDLE_VALUE || !WriteFile(h, buf + pos, len, &wr, NULL) || wr != len)
            die(L"RockboxPC couldn't write its files to this PC. Check that the "
                L"Windows drive has at least 100 MB free.");
        CloseHandle(h);
        pos += len;
    }
    free(buf);
    CloseHandle(CreateFileW(done, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, 0, NULL));
}

/* Fingerprint of some files on the iPod that change when it's used */
static uint32_t fingerprint(const wchar_t *const names[])
{
    uint32_t crc = crc32(0, (const Bytef *)root, wcslen(root) * sizeof (wchar_t));
    for (; *names; names++)
    {
        wchar_t p[PATHLEN];
        WIN32_FILE_ATTRIBUTE_DATA a;
        snwprintf(p, PATHLEN, L"%ls\\" RBDIR L"\\%ls", root, *names);
        if (!GetFileAttributesExW(p, GetFileExInfoStandard, &a))
            memset(&a, 0, sizeof (a));
        crc = crc32(crc, (const Bytef *)&a.ftLastWriteTime, sizeof (a.ftLastWriteTime));
        crc = crc32(crc, (const Bytef *)&a.nFileSizeLow, sizeof (a.nFileSizeLow));
    }
    return crc;
}

/* If the iPod was used since last time, its settings and resume point win over
 * the PC's. The database is separate, so one that was built on the PC stays until
 * the iPod has a newer one. Subfolders (such as game saves) are left alone. */
static void follow_ipod(void)
{
    static const wchar_t *const settings[] = {
        L"config.cfg", L"config.cfg.new", L".resume.cfg", L".resume.cfg.new",
        L".playlist_control", NULL };
    static const wchar_t *const database[] = { L"database_idx.tcd", NULL };

    wchar_t mark[PATHLEN], p[PATHLEN];
    char old[17] = "", now[17];
    DWORD n = 0;
    snprintf(now, sizeof (now), "%08x%08x", fingerprint(settings), fingerprint(database));
    snwprintf(mark, PATHLEN, L"%ls\\ipod-state", home);

    HANDLE h = CreateFileW(mark, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
    if (h != INVALID_HANDLE_VALUE)
    {
        ReadFile(h, old, 16, &n, NULL);
        CloseHandle(h);
    }
    bool new_settings = memcmp(old, now, 8), new_database = memcmp(old + 8, now + 8, 8);
    if (!new_settings && !new_database)
        return;

    WIN32_FIND_DATAW fd;
    snwprintf(p, PATHLEN, L"%ls\\*", overlay);
    HANDLE f = FindFirstFileW(p, &fd);
    if (f != INVALID_HANDLE_VALUE)
    {
        do
        {
            bool db = !_wcsnicmp(fd.cFileName, L"database", 8);
            if ((fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) ||
                !(db ? new_database : new_settings))
                continue;
            snwprintf(p, PATHLEN, L"%ls\\%ls", overlay, fd.cFileName);
            DeleteFileW(p);
        } while (FindNextFileW(f, &fd));
        FindClose(f);
    }

    h = CreateFileW(mark, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, 0, NULL);
    if (h != INVALID_HANDLE_VALUE)
    {
        WriteFile(h, now, 16, &n, NULL);
        CloseHandle(h);
    }
}

void rbpc_init(const char *root_override)
{
    CreateMutexW(NULL, FALSE, L"RockboxPC-running");
    if (GetLastError() == ERROR_ALREADY_EXISTS)
    {
        HWND w = FindWindowW(L"SDL_app", TITLE);
        if (w)
        {
            ShowWindow(w, SW_RESTORE);
            SetForegroundWindow(w);
        }
        ExitProcess(0);
    }

    find_ipod(root_override);

    wchar_t base[MAX_PATH];
    if (SHGetFolderPathW(NULL, CSIDL_LOCAL_APPDATA, NULL, 0, base) != S_OK)
        die(L"Windows didn't say where to keep RockboxPC's files.");
    snwprintf(home, PATHLEN, L"%ls\\RockboxPC", base);
    snwprintf(overlay, PATHLEN, L"%ls\\changes", home);
    CreateDirectoryW(home, NULL);
    CreateDirectoryW(overlay, NULL);
    unpack();
    follow_ipod();

    WideCharToMultiByte(CP_UTF8, 0, root, -1, root_utf8, sizeof (root_utf8), NULL, NULL);
    sim_root_dir = root_utf8;
    active = true;

    /* Finds the iPod bodies here, and doesn't hold the iPod's folder open */
    SetCurrentDirectoryW(payload);
    rbpc_window_prefs();
}
