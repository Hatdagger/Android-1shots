/* RockboxPC: iPod bodies in different colors, screen-only mode, right-click menu.
 *
 * Everything here runs on the SDL event thread. The bodies are drawn by skins.py.
 *
 * GPL v2 or later, like the rest of Rockbox. */
#define WIN32_LEAN_AND_MEAN
#define UNICODE
#include <windows.h>
#include <SDL.h>
#include <zlib.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "rockboxpc.h"
#include "config.h"
#include "sim-ui-defines.h"
#include "window-sdl.h"

#define MAX_SKINS   48
#define EDGE        8   /* grab area for resizing without a border */

enum
{
    CMD_SCREEN = 1, CMD_TOP, CMD_FULL, CMD_HELP, CMD_QUIT,
    CMD_SIZE = 20,
    CMD_SKIN = 100,
};

extern SDL_Window *sdlWindow;
extern bool background;     /* body shown around the screen */
extern double display_zoom;

static const int sizes[] = { 100, 150, 200, 300 };
#define NUM_SIZES (int)(sizeof (sizes) / sizeof (sizes[0]))

static struct { char id[24], name[40], group[24]; } skins[MAX_SKINS];
static int num_skins, skin, size = 100;
static bool on_top;
static HWND menu_owner;

/** choices are kept in player.ini **/

static void save(void)
{
    FILE *f = rbpc_home_file("player.ini", "w");
    if (!f)
        return;
    fprintf(f, "skin=%s\nscreen only=%d\nalways on top=%d\nsize=%d\n",
            num_skins ? skins[skin].id : "", !background, on_top, size);
    fclose(f);
}

void rbpc_window_prefs(void)
{
    char line[128], id[24];
    int n;
    FILE *f = rbpc_home_file(NULL, "r");
    while (f && num_skins < MAX_SKINS && fgets(line, sizeof (line), f))
        if (sscanf(line, "%23[^\t]\t%39[^\t]\t%23[^\r\n]", skins[num_skins].id,
                   skins[num_skins].name, skins[num_skins].group) == 3)
            num_skins++;
    if (f)
        fclose(f);

    f = rbpc_home_file("player.ini", "r");
    while (f && fgets(line, sizeof (line), f))
    {
        if (sscanf(line, "skin=%23[^\r\n]", id) == 1)
        {
            for (int i = 0; i < num_skins; i++)
                if (!strcmp(skins[i].id, id))
                    skin = i;
        }
        else if (sscanf(line, "screen only=%d", &n) == 1)
            background = background && !n;
        else if (sscanf(line, "always on top=%d", &n) == 1)
            on_top = n;
        else if (sscanf(line, "size=%d", &n) == 1 && n >= 50 && n <= 300)
            size = n;
    }
    if (f)
        fclose(f);
}

/** drawing **/

/* The current body as a 24-bit picture; the caller frees it */
SDL_Surface * rbpc_body(void)
{
    if (!num_skins)
        return NULL;
    char name[64];
    snprintf(name, sizeof (name), "skins/%s.skin", skins[skin].id);
    FILE *f = fopen(name, "rb"); /* the unpacked files are the current folder */
    if (!f)
        return NULL;

    SDL_Surface *s = NULL;
    uint32_t dim[2];
    fseek(f, 0, SEEK_END);
    long packed = ftell(f) - (long)sizeof (dim);
    fseek(f, 0, SEEK_SET);
    uint8_t *in = packed > 0 ? malloc(packed) : NULL;
    if (in && fread(dim, sizeof (dim), 1, f) == 1 && dim[0] <= 4096 && dim[1] <= 4096 &&
        fread(in, packed, 1, f) == 1)
    {
        uLongf len = dim[0] * dim[1] * 3;
        uint8_t *rgb = malloc(len);
        if (rgb && uncompress(rgb, &len, in, packed) == Z_OK && len == dim[0] * dim[1] * 3)
            s = SDL_CreateRGBSurfaceWithFormat(0, dim[0], dim[1], 24, SDL_PIXELFORMAT_RGB24);
        for (uint32_t y = 0; s && y < dim[1]; y++)
            memcpy((uint8_t *)s->pixels + y * s->pitch, rgb + y * dim[0] * 3, dim[0] * 3);
        free(rgb);
    }
    free(in);
    fclose(f);
    return s;
}

static void redraw(void)
{
    SDL_LockMutex(window_mutex);
    sdl_window_adjustment_needed(true);
    SDL_UnlockMutex(window_mutex);
}

/** window **/

/* Without a border: drag the picture to move, its edges to resize */
static SDL_HitTestResult SDLCALL hit_test(SDL_Window *w, const SDL_Point *p, void *data)
{
    int width, height;
    (void)data;
    if (background || (SDL_GetWindowFlags(w) & SDL_WINDOW_FULLSCREEN))
        return SDL_HITTEST_NORMAL;
    SDL_GetWindowSize(w, &width, &height);
    bool l = p->x < EDGE, r = p->x >= width - EDGE, t = p->y < EDGE, b = p->y >= height - EDGE;
    if (t)
        return l ? SDL_HITTEST_RESIZE_TOPLEFT : r ? SDL_HITTEST_RESIZE_TOPRIGHT : SDL_HITTEST_RESIZE_TOP;
    if (b)
        return l ? SDL_HITTEST_RESIZE_BOTTOMLEFT : r ? SDL_HITTEST_RESIZE_BOTTOMRIGHT : SDL_HITTEST_RESIZE_BOTTOM;
    return l ? SDL_HITTEST_RESIZE_LEFT : r ? SDL_HITTEST_RESIZE_RIGHT : SDL_HITTEST_DRAGGABLE;
}

/* Largest zoom up to the wanted one that fits on the monitor */
double rbpc_fitting(double zoom)
{
    SDL_Rect area;
    int w = background ? UI_WIDTH : LCD_WIDTH, h = background ? UI_HEIGHT : LCD_HEIGHT;
    int display = SDL_GetWindowDisplayIndex(sdlWindow);
    if (SDL_GetDisplayUsableBounds(display < 0 ? 0 : display, &area))
        return zoom;
    double max = SDL_min((double)area.w / w, (area.h - (background ? 32.0 : 0)) / h);
    return SDL_max(0.5, SDL_min(zoom, max));
}

/* Moves a window position so that the whole window is on its monitor */
void rbpc_keep_visible(int *x, int *y, int w, int h)
{
    SDL_Rect area;
    int display = SDL_GetWindowDisplayIndex(sdlWindow), title = background ? 32 : 0;
    if (SDL_GetDisplayUsableBounds(display < 0 ? 0 : display, &area))
        return;
    *x = SDL_max(area.x, SDL_min(*x, area.x + area.w - w));
    *y = SDL_max(area.y + title, SDL_min(*y, area.y + area.h - h));
}

void rbpc_set_size(int percent)
{
    size = percent;
    SDL_LockMutex(window_mutex);
    SDL_RestoreWindow(sdlWindow);
    display_zoom = rbpc_fitting(percent / 100.0);
    sdl_window_adjustment_needed(true);
    SDL_UnlockMutex(window_mutex);
    save();
}

void rbpc_toggle_screen_only(void)
{
    SDL_LockMutex(window_mutex);
    background = !background;
    SDL_SetWindowBordered(sdlWindow, background);
    sdl_window_adjustment_needed(true);
    SDL_UnlockMutex(window_mutex);
    save();
}

void rbpc_toggle_fullscreen(void)
{
    bool full = SDL_GetWindowFlags(sdlWindow) & SDL_WINDOW_FULLSCREEN;
    SDL_LockMutex(window_mutex);
    SDL_SetWindowFullscreen(sdlWindow, full ? 0 : SDL_WINDOW_FULLSCREEN_DESKTOP);
    SDL_UnlockMutex(window_mutex);
    redraw();
}

static void set_skin(int i)
{
    if (!num_skins)
        return;
    skin = (i + num_skins) % num_skins;
    if (!background)
        rbpc_toggle_screen_only();
    else
        redraw();
    save();
}

void rbpc_step_skin(int step)
{
    set_skin(skin + step);
}

/** right-click menu **/

void rbpc_menu_command(int cmd)
{
    SDL_Event quit = { .type = SDL_QUIT };
    if (cmd >= CMD_SKIN && cmd < CMD_SKIN + num_skins)
        set_skin(cmd - CMD_SKIN);
    else if (cmd >= CMD_SIZE && cmd < CMD_SIZE + NUM_SIZES)
        rbpc_set_size(sizes[cmd - CMD_SIZE]);
    else switch (cmd)
    {
    case CMD_SCREEN: rbpc_toggle_screen_only(); break;
    case CMD_FULL: rbpc_toggle_fullscreen(); break;
    case CMD_HELP: rbpc_help(); break;
    case CMD_QUIT: SDL_PushEvent(&quit); break;
    case CMD_TOP:
        on_top = !on_top;
        SDL_SetWindowAlwaysOnTop(sdlWindow, on_top);
        save();
        break;
    }
}

/* Called from the input window's own message handler, so that Rockbox and the
 * music carry on while the menu is open */
void rbpc_show_menu(void)
{
    static bool open;
    if (open)
        return;
    open = true;

    HMENU menu = CreatePopupMenu(), bodies = CreatePopupMenu(), zoom = CreatePopupMenu();
    for (int i = 0; i < num_skins; i++)
    {
        if (i && strcmp(skins[i].group, skins[i - 1].group))
            AppendMenuA(bodies, MF_SEPARATOR, 0, NULL);
        AppendMenuA(bodies, MF_STRING | (i == skin && background ? MF_CHECKED : 0),
                    CMD_SKIN + i, skins[i].name);
    }
    for (int i = 0; i < NUM_SIZES; i++)
    {
        char text[16];
        snprintf(text, sizeof (text), "%d%%", sizes[i]);
        AppendMenuA(zoom, MF_STRING | (sizes[i] == size ? MF_CHECKED : 0), CMD_SIZE + i, text);
    }
    AppendMenuA(menu, MF_POPUP, (UINT_PTR)bodies, "iPod color and theme");
    AppendMenuA(menu, MF_STRING | (background ? 0 : MF_CHECKED), CMD_SCREEN, "Screen only\tTab");
    AppendMenuA(menu, MF_SEPARATOR, 0, NULL);
    AppendMenuA(menu, MF_POPUP, (UINT_PTR)zoom, "Size");
    AppendMenuA(menu, MF_STRING | (SDL_GetWindowFlags(sdlWindow) & SDL_WINDOW_FULLSCREEN ? MF_CHECKED : 0),
                CMD_FULL, "Full screen\tF11");
    AppendMenuA(menu, MF_STRING | (on_top ? MF_CHECKED : 0), CMD_TOP, "Always on top");
    AppendMenuA(menu, MF_SEPARATOR, 0, NULL);
    AppendMenuA(menu, MF_STRING, CMD_HELP, "Controls\tF1");
    AppendMenuA(menu, MF_STRING, CMD_QUIT, "Quit");

    POINT p;
    GetCursorPos(&p);
    SetForegroundWindow(menu_owner); /* or a click elsewhere wouldn't close it */
    int cmd = TrackPopupMenu(menu, TPM_RETURNCMD | TPM_RIGHTBUTTON, p.x, p.y, 0, menu_owner, NULL);
    DestroyMenu(menu);
    SDL_RaiseWindow(sdlWindow);
    open = false;
    if (cmd)
        rbpc_menu_command(cmd);
}

/* Sees every message before SDL does. The draggable picture in screen-only mode
 * counts as a title bar, for which SDL has no right-click event. */
static void SDLCALL message_hook(void *data, void *w, unsigned int msg, Uint64 wp, Sint64 lp)
{
    (void)data; (void)w; (void)lp;
    if (w != menu_owner && (msg == WM_RBUTTONUP ||
        (msg == WM_NCRBUTTONDOWN && wp == HTCAPTION && !background)))
        PostMessageW(menu_owner, WM_RBPC_MENU, 0, 0);
}

void rbpc_window_ready(void *input_window)
{
    menu_owner = input_window;
    if (size != 100)
    {
        double z = rbpc_fitting(size / 100.0);
        SDL_SetWindowSize(sdlWindow, z * (background ? UI_WIDTH : LCD_WIDTH),
                          z * (background ? UI_HEIGHT : LCD_HEIGHT));
        SDL_SetWindowPosition(sdlWindow, SDL_WINDOWPOS_CENTERED, SDL_WINDOWPOS_CENTERED);
    }
    SDL_SetWindowBordered(sdlWindow, background);
    SDL_SetWindowAlwaysOnTop(sdlWindow, on_top);
    SDL_SetWindowHitTest(sdlWindow, hit_test, NULL);
    SDL_SetWindowsMessageHook(message_hook, NULL);
}
