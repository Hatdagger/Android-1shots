/* RockboxPC: control from the iPod's own buttons while it's plugged in.
 *
 * Rockbox on the iPod acts as a USB keypad (apps/usb_keymaps.c). This listens to
 * that one device with the Windows Raw Input API and turns its reports back
 * into the button that was pressed. Two keypad modes are understood:
 *  - Multimedia (the iPod's default): every button works, but the iPod doesn't
 *    report long presses. Works while another window is in front.
 *  - Presentation: long presses too, but these arrive as ordinary keys, so only
 *    while the player's window is in front.
 *
 * GPL v2 or later, like the rest of Rockbox. */
#define WIN32_LEAN_AND_MEAN
#define UNICODE
#include <windows.h>
#include <SDL.h>
#include <stdbool.h>
#include <stdlib.h>
#include <wchar.h>
#include "config.h"
#include "button.h"
#include "rockboxpc.h"
#include "button-sdl.h"
#include "system-sdl.h"

#define HOTKEY_BASE     1
#define TIMER_HOLD      50
#define TIMER_DRIVE     51
#define TIMER_HOTKEY    100   /* + hotkey id */
#define HOLD_GAP_MS     400   /* held buttons repeat faster than this */
#define STOP_GAP_MS     250
#define ECHO_MS         200

extern const char *sim_root_dir;

/* Lets tests feed in reports: wParam 1 = consumer usage, 2 = virtual key,
 * 3 = virtual key with Shift, 4 = menu command; lParam = the code */
#define WM_RBPC_TEST    (WM_APP + 1)

static HWND hwnd;
static bool have_ipod;
static bool shift_down;
static DWORD consumer_time;
static int held;                /* button in a long press */
static DWORD held_time;

static const struct { UINT vk; int cmd; } media_keys[] =
{
    { VK_VOLUME_MUTE, APPCOMMAND_VOLUME_MUTE },
    { VK_VOLUME_DOWN, APPCOMMAND_VOLUME_DOWN },
    { VK_VOLUME_UP, APPCOMMAND_VOLUME_UP },
    { VK_MEDIA_NEXT_TRACK, APPCOMMAND_MEDIA_NEXTTRACK },
    { VK_MEDIA_PREV_TRACK, APPCOMMAND_MEDIA_PREVIOUSTRACK },
    { VK_MEDIA_STOP, APPCOMMAND_MEDIA_STOP },
    { VK_MEDIA_PLAY_PAUSE, APPCOMMAND_MEDIA_PLAY_PAUSE },
};
#define NUM_MEDIA (int)(sizeof (media_keys) / sizeof (media_keys[0]))

static void post(int button)
{
    sim_enter_irq_handler();
    if (!button_queue_full())
        button_queue_post(button, 0);
    sim_exit_irq_handler();
}

static void end_hold(void)
{
    if (held)
        post(held | BUTTON_REL);
    held = 0;
    KillTimer(hwnd, TIMER_HOLD);
}

static void click(int button)
{
    end_hold();
    post(button);
    post(button | BUTTON_REL);
}

/* The iPod repeats these for as long as the button is held */
static void hold(int button)
{
    if (held != button)
    {
        end_hold();
        post(button);
        held = button;
        SetTimer(hwnd, TIMER_HOLD, 50, NULL);
    }
    post(button | BUTTON_REPEAT);
    held_time = GetTickCount();
}

static void wheel(int direction)
{
    end_hold();
    sim_enter_irq_handler();
    rbpc_wheel(direction);
    sim_exit_irq_handler();
}

/* Multimedia mode: usage numbers from the USB HID consumer page */
static void consumer_report(int usage)
{
    static DWORD stop_time;
    DWORD now = GetTickCount();
    consumer_time = now;
    switch (usage)
    {
    case 0xE9: wheel(1); break;                 /* volume up */
    case 0xEA: wheel(-1); break;                /* volume down */
    case 0xE2: click(BUTTON_SELECT); break;     /* mute */
    case 0xCD: click(BUTTON_PLAY); break;       /* play/pause */
    case 0xB5: click(BUTTON_RIGHT); break;      /* next track */
    case 0xB6: click(BUTTON_LEFT); break;       /* previous track */
    case 0xB7:                                  /* stop */
        /* Menu sends this once, holding Play sends it over and over */
        if (now - stop_time > STOP_GAP_MS)
            click(BUTTON_MENU);
        stop_time = now;
        break;
    }
}

/* Presentation mode: ordinary keys */
static const struct { UINT vk; int sdl; bool shift; int button; bool hold; }
    present_keys[] =
{
    { VK_F5,         SDLK_F5,     false, BUTTON_PLAY,   false },
    { VK_ESCAPE,     SDLK_ESCAPE, false, BUTTON_PLAY,   true  },
    { 'P',           SDLK_p,      false, BUTTON_LEFT,   false },
    { 'N',           SDLK_n,      false, BUTTON_RIGHT,  false },
    { VK_HOME,       SDLK_HOME,   false, BUTTON_LEFT,   true  },
    { VK_END,        SDLK_END,    false, BUTTON_RIGHT,  true  },
    { VK_OEM_PERIOD, SDLK_PERIOD, false, BUTTON_MENU,   false },
    { VK_OEM_COMMA,  SDLK_COMMA,  false, BUTTON_MENU,   true  },
    { VK_RETURN,     SDLK_RETURN, false, BUTTON_SELECT, false },
    { VK_RETURN,     SDLK_RETURN, true,  BUTTON_SELECT, true  },
    { VK_TAB,        SDLK_TAB,    false, BUTTON_SCROLL_FWD,  false },
    { VK_TAB,        SDLK_TAB,    true,  BUTTON_SCROLL_BACK, false },
};
#define NUM_PRESENT (int)(sizeof (present_keys) / sizeof (present_keys[0]))

static struct { int sdl; DWORD time; bool dropped; } echo[NUM_PRESENT];

static void key_report(UINT vk, bool shift)
{
    for (int i = 0; i < NUM_PRESENT; i++)
    {
        if (present_keys[i].vk != vk || present_keys[i].shift != shift)
            continue;

        echo[i].sdl = present_keys[i].sdl;
        echo[i].time = GetTickCount() | 1;
        if (!sdl_app_has_input_focus)
            return; /* these keys are going to some other program */

        int b = present_keys[i].button;
        if (b == BUTTON_SCROLL_FWD || b == BUTTON_SCROLL_BACK)
            wheel(b == BUTTON_SCROLL_FWD ? 1 : -1);
        else if (present_keys[i].hold)
            hold(b);
        else
            click(b);
        return;
    }
}

/* Windows also types the iPod's keys into the window. True if this is one of
 * those, which key_report() has already dealt with. */
bool rbpc_input_is_echo(int sdl_key, bool pressed)
{
    for (int i = 0; i < NUM_PRESENT; i++)
    {
        if (echo[i].sdl != sdl_key)
            continue;
        if (pressed)
            echo[i].dropped = echo[i].time && GetTickCount() - echo[i].time < ECHO_MS;
        if (echo[i].dropped)
        {
            if (!pressed)
                echo[i].dropped = false;
            return true;
        }
    }
    return false;
}

/* Rockbox keeps Apple's USB ids: vendor 05AC, iPods are products 12xx */
static bool is_ipod(HANDLE dev)
{
    wchar_t name[512] = L"";
    UINT n = 511;
    if (!dev || GetRawInputDeviceInfoW(dev, RIDI_DEVICENAME, name, &n) == (UINT)-1)
        return false;
    _wcsupr(name);
    return wcsstr(name, L"VID_05AC&PID_12") != NULL;
}

/* While the iPod is there, keep its wheel from changing the PC's own volume and
 * its buttons from also controlling other players */
static void grab_media_keys(bool on)
{
    for (int i = 0; i < NUM_MEDIA; i++)
    {
        if (on)
            RegisterHotKey(hwnd, HOTKEY_BASE + i, 0, media_keys[i].vk);
        else
            UnregisterHotKey(hwnd, HOTKEY_BASE + i);
    }
}

static void look_for_ipod(void)
{
    UINT n = 0;
    bool found = false;
    GetRawInputDeviceList(NULL, &n, sizeof (RAWINPUTDEVICELIST));
    RAWINPUTDEVICELIST *list = calloc(n + 8, sizeof (*list));
    if (!list)
        return;
    n += 8;
    UINT got = GetRawInputDeviceList(list, &n, sizeof (*list));
    for (UINT i = 0; got != (UINT)-1 && i < got; i++)
        if (is_ipod(list[i].hDevice))
            found = true;
    free(list);

    if (found != have_ipod)
        grab_media_keys(found);
    have_ipod = found;
}

static void raw_input(HRAWINPUT h)
{
    union { RAWINPUT ri; BYTE bytes[1024]; } u;
    UINT size = sizeof (u);
    if (GetRawInputData(h, RID_INPUT, &u, &size, sizeof (RAWINPUTHEADER)) == (UINT)-1)
        return;
    if (!is_ipod(u.ri.header.hDevice))
        return;

    if (u.ri.header.dwType == RIM_TYPEHID)
    {
        /* report id 2, then the usage as 16 bits; 0 when let go */
        const RAWHID *hid = &u.ri.data.hid;
        for (DWORD i = 0; i < hid->dwCount; i++)
        {
            const BYTE *r = hid->bRawData + i * hid->dwSizeHid;
            if (hid->dwSizeHid >= 3 && r[0] == 2 && (r[1] | r[2]))
                consumer_report(r[1] | r[2] << 8);
        }
    }
    else if (u.ri.header.dwType == RIM_TYPEKEYBOARD)
    {
        UINT vk = u.ri.data.keyboard.VKey;
        bool down = !(u.ri.data.keyboard.Flags & RI_KEY_BREAK);
        if (vk == VK_SHIFT)
            shift_down = down;
        else if (down)
            key_report(vk, shift_down);
    }
}

static void check_drive(void)
{
    /* Only for a plain drive letter. Doesn't touch the iPod's disk. */
    static int missing;
    char c = sim_root_dir[0] & ~0x20;
    if (sim_root_dir[1] != ':' || c < 'A' || c > 'Z')
        return;
    missing = (GetLogicalDrives() >> (c - 'A')) & 1 ? 0 : missing + 1;
    if (missing == 2)
        ExitProcess(0); /* unplugged; the music is gone with it */
}

static LRESULT CALLBACK wndproc(HWND w, UINT msg, WPARAM wp, LPARAM lp)
{
    switch (msg)
    {
    case WM_INPUT:
        raw_input((HRAWINPUT)lp);
        break; /* DefWindowProc cleans up */
    case WM_INPUT_DEVICE_CHANGE:
        look_for_ipod();
        return 0;
    case WM_HOTKEY:
        /* Find out first whether it came from the iPod */
        SetTimer(w, TIMER_HOTKEY + wp, 60, NULL);
        return 0;
    case WM_TIMER:
        if (wp == TIMER_HOLD)
        {
            if (held && GetTickCount() - held_time > HOLD_GAP_MS)
                end_hold();
        }
        else if (wp == TIMER_DRIVE)
            check_drive();
        else if (wp >= TIMER_HOTKEY + HOTKEY_BASE &&
                 wp < TIMER_HOTKEY + HOTKEY_BASE + (WPARAM)NUM_MEDIA)
        {
            KillTimer(w, wp);
            /* Not the iPod: a PC keyboard's media key does its usual job */
            if (GetTickCount() - consumer_time > ECHO_MS)
                DefWindowProcW(w, WM_APPCOMMAND, (WPARAM)w,
                    MAKELPARAM(0, media_keys[wp - TIMER_HOTKEY - HOTKEY_BASE].cmd));
        }
        return 0;
    case WM_RBPC_MENU:
        rbpc_show_menu();
        return 0;
    case WM_RBPC_TEST:
        if (wp == 1)
            consumer_report(lp);
        else if (wp == 4)
            rbpc_menu_command(lp);
        else
            key_report(lp, wp == 3);
        return 0;
    }
    return DefWindowProcW(w, msg, wp, lp);
}

static DWORD WINAPI message_thread(void *text)
{
    static LONG open;
    if (!InterlockedExchange(&open, 1))
    {
        MessageBoxA(NULL, text, "RockboxPC", MB_OK | MB_ICONINFORMATION | MB_SETFOREGROUND);
        InterlockedExchange(&open, 0);
    }
    return 0;
}

void rbpc_message(const char *text)
{
    HANDLE t = CreateThread(NULL, 0, message_thread, (void *)text, 0, NULL);
    if (t)
        CloseHandle(t);
}

void rbpc_input_init(void)
{
    WNDCLASSW wc = { .lpfnWndProc = wndproc, .lpszClassName = L"RockboxPC-input",
                     .hInstance = GetModuleHandleW(NULL) };
    RegisterClassW(&wc);
    /* Never shown. Not message-only, since those can't pass on media keys. */
    hwnd = CreateWindowW(wc.lpszClassName, L"", WS_POPUP, 0, 0, 0, 0, NULL, NULL,
                         wc.hInstance, NULL);
    if (!hwnd)
        return;
    rbpc_window_ready(hwnd);

    RAWINPUTDEVICE rid[] =
    {
        { 0x01, 0x06, RIDEV_INPUTSINK | RIDEV_DEVNOTIFY, hwnd },  /* keyboards */
        { 0x0C, 0x01, RIDEV_INPUTSINK | RIDEV_DEVNOTIFY, hwnd },  /* media keys */
    };
    RegisterRawInputDevices(rid, 2, sizeof (rid[0]));
    look_for_ipod();
    SetTimer(hwnd, TIMER_DRIVE, 1000, NULL);
}
