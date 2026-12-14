/*
 * Tugboat offline Steam layer: a small stand-in for steam_api64.dll so the game runs without the
 * Steam client, which can't run on Android. It does not emulate Steam: no ownership, achievements,
 * friends, workshop or networking. It only lets the game start its Steam code, gives it a player
 * name, and keeps Steam Cloud save files ("Remote Storage") as ordinary files in
 * %APPDATA%\TugboatSaves (so re-importing the game keeps them). Every other Steam call answers
 * 0 / false / nothing.
 */
typedef unsigned long long u64;
typedef long long i64;
typedef int i32;
typedef unsigned int u32;
typedef void *HANDLE;

#define IMPORT __declspec(dllimport)
IMPORT HANDLE CreateFileA(const char *, u32, u32, void *, u32, u32, HANDLE);
IMPORT int ReadFile(HANDLE, void *, u32, u32 *, void *);
IMPORT int WriteFile(HANDLE, const void *, u32, u32 *, void *);
IMPORT int CloseHandle(HANDLE);
IMPORT int GetFileSizeEx(HANDLE, i64 *);
IMPORT int DeleteFileA(const char *);
IMPORT int CreateDirectoryA(const char *, void *);
IMPORT u32 GetModuleFileNameA(HANDLE, char *, u32);
IMPORT u32 GetFileAttributesA(const char *);
IMPORT HANDLE FindFirstFileA(const char *, void *);
IMPORT int FindNextFileA(HANDLE, void *);
IMPORT int FindClose(HANDLE);
IMPORT int MoveFileExA(const char *, const char *, u32);
IMPORT u32 GetEnvironmentVariableA(const char *, char *, u32);

#define INVALID_HANDLE ((HANDLE)(i64)-1)
#define GENERIC_READ 0x80000000u
#define GENERIC_WRITE 0x40000000u
#define CREATE_ALWAYS 2
#define OPEN_EXISTING 3
#define FILE_ATTRIBUTE_NORMAL 0x80
#define INVALID_ATTR 0xFFFFFFFFu
#define FILE_ATTRIBUTE_DIRECTORY 0x10

/* the compiler may emit these */
void *memset(void *d, int c, u64 n) { unsigned char *p = d; while (n--) *p++ = (unsigned char)c; return d; }
void *memcpy(void *d, const void *s, u64 n) { unsigned char *a = d; const unsigned char *b = s; while (n--) *a++ = *b++; return d; }
int _fltused = 0;

char g_dummy_interface[65536];
static char g_dir[600];
static char g_path[900];
static char g_name_out[300];

static u64 slen(const char *s) { u64 n = 0; while (s && s[n]) n++; return n; }

static void save_dir(void) {
    if (g_dir[0]) return;
    u32 n = GetEnvironmentVariableA("APPDATA", g_dir, 400);          /* C:\users\<user>\AppData\Roaming */
    if (n == 0 || n >= 400) {
        n = GetModuleFileNameA(0, g_dir, 400);
        while (n > 0 && g_dir[n - 1] != '\\' && g_dir[n - 1] != '/') n--;   /* else the game's folder */
    }
    else g_dir[n++] = '\\';
    const char *sub = "TugboatSaves";
    for (u64 i = 0; sub[i]; i++) g_dir[n++] = sub[i];
    g_dir[n] = 0;
    CreateDirectoryA(g_dir, 0);
}

/* <save folder>\<name>, with any folder separators in the name flattened */
static const char *path_for(const char *name) {
    save_dir();
    u64 n = 0, d = slen(g_dir);
    for (u64 i = 0; i < d; i++) g_path[n++] = g_dir[i];
    g_path[n++] = '\\';
    for (u64 i = 0; name && name[i] && n < sizeof(g_path) - 1; i++) {
        char c = name[i];
        if (c == '\\' || c == '/' || c == ':' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') c = '_';
        g_path[n++] = c;
    }
    g_path[n] = 0;
    return g_path;
}

/* ---------------------------------------------------------------- start-up */
i32 SteamInternal_SteamAPI_Init(const char *versions, char *err) { (void)versions; if (err) err[0] = 0; return 0; /* OK */ }
i32 SteamAPI_GetHSteamUser(void) { return 1; }
i32 SteamAPI_GetHSteamPipe(void) { return 1; }
i32 SteamAPI_ISteamUser_GetHSteamUser(void *self) { (void)self; return 1; }
u64 SteamAPI_IsSteamRunning(void) { return 1; }
u64 SteamAPI_RestartAppIfNecessary(u32 app) { (void)app; return 0; }
void *SteamInternal_CreateInterface(const char *v) { (void)v; return g_dummy_interface; }
void *SteamInternal_FindOrCreateUserInterface(i32 u, const char *v) { (void)u; (void)v; return g_dummy_interface; }
void *SteamInternal_FindOrCreateGameServerInterface(i32 u, const char *v) { (void)u; (void)v; return g_dummy_interface; }
void *SteamInternal_ContextInit(void *ctx) { (void)ctx; return g_dummy_interface; }

/* ---------------------------------------------------------------- player */
const char *SteamAPI_ISteamFriends_GetPersonaName(void *self) { (void)self; return "Tugboat"; }
u64 SteamAPI_ISteamUser_BLoggedOn(void *self) { (void)self; return 1; }
const char *SteamAPI_ISteamFriends_GetFriendPersonaName(void *self, u64 id) { (void)self; (void)id; return "Tugboat"; }
/* text answers are never NULL, so the game's language and text code has something to work with */
const char *SteamAPI_ISteamApps_GetCurrentGameLanguage(void *self) { (void)self; return "english"; }
const char *SteamAPI_ISteamApps_GetAvailableGameLanguages(void *self) { (void)self; return "english"; }
const char *SteamAPI_ISteamUtils_GetSteamUILanguage(void *self) { (void)self; return "english"; }
const char *SteamAPI_ISteamUtils_GetIPCountry(void *self) { (void)self; return "GB"; }

/* ---------------------------------------------------------------- saves (Steam Cloud -> local files) */
u64 SteamAPI_ISteamRemoteStorage_FileWrite(void *self, const char *name, const void *data, i32 size) {
    (void)self;
    if (!name || size < 0) return 0;
    /* write to a temporary file, then swap it in, so a crash mid-save never leaves a half save */
    const char *final_path = path_for(name);
    char tmp[920]; u64 n = slen(final_path);
    for (u64 i = 0; i < n; i++) tmp[i] = final_path[i];
    tmp[n] = '.'; tmp[n + 1] = 't'; tmp[n + 2] = 'm'; tmp[n + 3] = 'p'; tmp[n + 4] = 0;
    HANDLE h = CreateFileA(tmp, GENERIC_WRITE, 0, 0, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, 0);
    if (h == INVALID_HANDLE) return 0;
    u32 done = 0;
    int ok = size == 0 || (WriteFile(h, data, (u32)size, &done, 0) && done == (u32)size);
    CloseHandle(h);
    if (!ok) { DeleteFileA(tmp); return 0; }
    return MoveFileExA(tmp, path_for(name), 1 /* MOVEFILE_REPLACE_EXISTING */) ? 1 : 0;
}

i32 SteamAPI_ISteamRemoteStorage_FileRead(void *self, const char *name, void *data, i32 size) {
    (void)self;
    if (!name || !data || size <= 0) return 0;
    HANDLE h = CreateFileA(path_for(name), GENERIC_READ, 1, 0, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, 0);
    if (h == INVALID_HANDLE) return 0;
    u32 done = 0;
    if (!ReadFile(h, data, (u32)size, &done, 0)) done = 0;
    CloseHandle(h);
    return (i32)done;
}

u64 SteamAPI_ISteamRemoteStorage_FileExists(void *self, const char *name) {
    (void)self;
    if (!name) return 0;
    u32 a = GetFileAttributesA(path_for(name));
    return a != INVALID_ATTR && !(a & FILE_ATTRIBUTE_DIRECTORY);
}
u64 SteamAPI_ISteamRemoteStorage_FilePersisted(void *self, const char *name) { return SteamAPI_ISteamRemoteStorage_FileExists(self, name); }

i32 SteamAPI_ISteamRemoteStorage_GetFileSize(void *self, const char *name) {
    (void)self;
    if (!name) return 0;
    HANDLE h = CreateFileA(path_for(name), GENERIC_READ, 1, 0, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, 0);
    if (h == INVALID_HANDLE) return 0;
    i64 size = 0;
    if (!GetFileSizeEx(h, &size)) size = 0;
    CloseHandle(h);
    return (i32)size;
}

u64 SteamAPI_ISteamRemoteStorage_FileDelete(void *self, const char *name) { (void)self; return name && DeleteFileA(path_for(name)) ? 1 : 0; }
u64 SteamAPI_ISteamRemoteStorage_FileForget(void *self, const char *name) { (void)self; (void)name; return 1; }
i64 SteamAPI_ISteamRemoteStorage_GetFileTimestamp(void *self, const char *name) { (void)self; (void)name; return 0; }
u64 SteamAPI_ISteamRemoteStorage_IsCloudEnabledForAccount(void *self) { (void)self; return 1; }
u64 SteamAPI_ISteamRemoteStorage_IsCloudEnabledForApp(void *self) { (void)self; return 1; }
u64 SteamAPI_ISteamRemoteStorage_GetQuota(void *self, u64 *total, u64 *avail) {
    (void)self;
    if (total) *total = 1ull << 30;
    if (avail) *avail = 1ull << 30;
    return 1;
}

/* WIN32_FIND_DATAA: name at offset 44, size high/low at 28/32 */
typedef struct { unsigned char raw[320]; } FindData;

static int list_saves(i32 want, const char **name_out, i32 *size_out) {
    save_dir();
    char pattern[620]; u64 n = slen(g_dir);
    for (u64 i = 0; i < n; i++) pattern[i] = g_dir[i];
    pattern[n] = '\\'; pattern[n + 1] = '*'; pattern[n + 2] = 0;
    FindData fd;
    HANDLE h = FindFirstFileA(pattern, &fd);
    if (h == INVALID_HANDLE) return 0;
    i32 count = 0;
    do {
        u32 attr = *(u32 *)fd.raw;
        const char *fname = (const char *)fd.raw + 44;
        u64 fl = slen(fname);
        int is_tmp = fl > 4 && fname[fl - 4] == '.' && fname[fl - 3] == 't' && fname[fl - 2] == 'm' && fname[fl - 1] == 'p';
        if (attr & FILE_ATTRIBUTE_DIRECTORY || is_tmp) continue;
        if (count == want && name_out) {
            u64 k = 0;
            for (; fname[k] && k < sizeof(g_name_out) - 1; k++) g_name_out[k] = fname[k];
            g_name_out[k] = 0;
            *name_out = g_name_out;
            if (size_out) *size_out = (i32)*(u32 *)(fd.raw + 32);
        }
        count++;
    } while (FindNextFileA(h, &fd));
    FindClose(h);
    return count;
}

i32 SteamAPI_ISteamRemoteStorage_GetFileCount(void *self) { (void)self; return list_saves(-1, 0, 0); }
const char *SteamAPI_ISteamRemoteStorage_GetFileNameAndSize(void *self, i32 index, i32 *size) {
    (void)self;
    const char *name = "";
    if (size) *size = 0;
    list_saves(index, &name, size);
    return name;
}
