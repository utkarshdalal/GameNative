/*
 * gw2pad_mumble.exe - runs inside Wine next to Guild Wars 2.
 *
 * GW2 publishes the player's position through the MumbleLink shared memory
 * (https://wiki.guildwars2.com/wiki/API:MumbleLink). Android can't see Wine's
 * shared memory, so this program copies the first 1364 bytes of it (header,
 * camera, identity and the GW2 context block) into "mumble.bin" next to this
 * exe about 20 times a second. The GW2 pad app reads that file to draw the map.
 *
 * It only reads MumbleLink, the interface ArenaNet provides for this purpose.
 * Built without the C runtime so it stays tiny and simple to run under Wine.
 */
typedef unsigned int UINT;
typedef unsigned long DWORD;
typedef int BOOL;
typedef void *HANDLE;
typedef unsigned short WCHAR;
typedef unsigned long long SIZE_T;

#define WINAPI __stdcall
#define IMPORT __declspec(dllimport)
#define INVALID_HANDLE_VALUE ((HANDLE)(long long)-1)
#define PAGE_READWRITE 0x04
#define FILE_MAP_READ 0x0004
#define GENERIC_WRITE 0x40000000
#define CREATE_ALWAYS 2
#define FILE_ATTRIBUTE_NORMAL 0x80
#define MOVEFILE_REPLACE_EXISTING 0x1

IMPORT HANDLE WINAPI OpenFileMappingW(DWORD, BOOL, const WCHAR *);
IMPORT HANDLE WINAPI CreateFileMappingW(HANDLE, void *, DWORD, DWORD, DWORD, const WCHAR *);
IMPORT void *WINAPI MapViewOfFile(HANDLE, DWORD, DWORD, DWORD, SIZE_T);
IMPORT HANDLE WINAPI CreateFileW(const WCHAR *, DWORD, DWORD, void *, DWORD, DWORD, HANDLE);
IMPORT BOOL WINAPI WriteFile(HANDLE, const void *, DWORD, DWORD *, void *);
IMPORT BOOL WINAPI CloseHandle(HANDLE);
IMPORT BOOL WINAPI MoveFileExW(const WCHAR *, const WCHAR *, DWORD);
IMPORT DWORD WINAPI GetModuleFileNameW(HANDLE, WCHAR *, DWORD);
IMPORT void WINAPI Sleep(DWORD);
IMPORT DWORD WINAPI GetTickCount(void);
IMPORT void WINAPI ExitProcess(UINT);

#define LINK_SIZE 5460   /* full LinkedMem struct */
#define COPY_SIZE 1364   /* through the end of the 256-byte context block */
#define INTERVAL_MS 20
#define IDLE_EXIT_MS (90u * 1000u)          /* GW2 stopped updating: it has closed */
#define NEVER_STARTED_EXIT_MS (45u * 60u * 1000u)

static WCHAR out_path[520];
static WCHAR tmp_path[520];
static unsigned char buffer[COPY_SIZE];

/* The compiler may emit calls to these even without a C runtime. */
void *memcpy(void *d, const void *s, SIZE_T n) {
    unsigned char *dd = d; const unsigned char *ss = s;
    while (n--) *dd++ = *ss++;
    return d;
}
void *memset(void *d, int c, SIZE_T n) {
    unsigned char *dd = d;
    while (n--) *dd++ = (unsigned char)c;
    return d;
}

static void build_paths(void) {
    DWORD n = GetModuleFileNameW(0, out_path, 500);
    DWORD cut = 0;
    for (DWORD i = 0; i < n; i++) if (out_path[i] == '\\' || out_path[i] == '/') cut = i + 1;
    static const WCHAR bin[] = {'m','u','m','b','l','e','.','b','i','n',0};
    static const WCHAR tmp[] = {'m','u','m','b','l','e','.','t','m','p',0};
    for (DWORD i = 0; i < cut; i++) tmp_path[i] = out_path[i];
    for (DWORD i = 0; bin[i]; i++) { out_path[cut + i] = bin[i]; out_path[cut + i + 1] = 0; }
    for (DWORD i = 0; tmp[i]; i++) { tmp_path[cut + i] = tmp[i]; tmp_path[cut + i + 1] = 0; }
}

/* Write to a temp file, then rename over mumble.bin so readers never see half a frame. */
static void publish(void) {
    HANDLE f = CreateFileW(tmp_path, GENERIC_WRITE, 0, 0, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, 0);
    if (f == INVALID_HANDLE_VALUE) return;
    DWORD written = 0;
    BOOL ok = WriteFile(f, buffer, COPY_SIZE, &written, 0);
    CloseHandle(f);
    if (ok && written == COPY_SIZE) MoveFileExW(tmp_path, out_path, MOVEFILE_REPLACE_EXISTING);
}

void start(void) {
    static const WCHAR name[] = {'M','u','m','b','l','e','L','i','n','k',0};
    build_paths();

    /* GW2 creates "MumbleLink" itself; if we're first, create it so GW2 attaches to ours. */
    HANDLE map = OpenFileMappingW(FILE_MAP_READ, 0, name);
    if (!map) map = CreateFileMappingW(INVALID_HANDLE_VALUE, 0, PAGE_READWRITE, 0, LINK_SIZE, name);
    if (!map) ExitProcess(1);
    const volatile unsigned char *link = MapViewOfFile(map, FILE_MAP_READ, 0, 0, LINK_SIZE);
    if (!link) ExitProcess(2);

    DWORD started = GetTickCount();
    DWORD last_change = started;
    UINT last_tick = 0;
    int seen_game = 0;

    for (;;) {
        UINT tick = *(const volatile UINT *)(link + 4);
        DWORD now = GetTickCount();
        if (tick != last_tick) {
            last_tick = tick;
            last_change = now;
            if (tick != 0) seen_game = 1;
            for (int i = 0; i < COPY_SIZE; i++) buffer[i] = link[i];
            publish();
        }
        if (seen_game && now - last_change > IDLE_EXIT_MS) break;
        if (!seen_game && now - started > NEVER_STARTED_EXIT_MS) break;
        Sleep(INTERVAL_MS);
    }
    ExitProcess(0);
}
