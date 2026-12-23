/* RockboxPC: runs the Rockbox simulator straight from an iPod's drive.
 * GPL v2 or later, like the rest of Rockbox. */
#ifndef ROCKBOXPC_H
#define ROCKBOXPC_H
#include <stdbool.h>
#include <stddef.h>
#include <stdio.h>

enum rbpc_intent
{
    RBPC_READ,      /* open for reading, stat, exists, load code */
    RBPC_WRITE,     /* open for writing, keeping what's in the file */
    RBPC_CREATE,    /* open for writing, contents will be replaced */
    RBPC_DIR,       /* directory listing */
};

/* Finds the iPod, unpacks the PC codecs and plugins, sets sim_root_dir */
void rbpc_init(const char *root_override);
/* Sends paths below /.rockbox to the PC's own copy where needed */
void rbpc_redirect(char *ospath, size_t bufsize, enum rbpc_intent intent);
/* These return true if they handled the call, with the result in *rc */
bool rbpc_remove(const char *ospath, int *rc);
bool rbpc_rename(const char *osold, const char *osnew, int *rc);
bool rbpc_mkdir(const char *ospath, int *rc);
bool rbpc_rmdir(const char *ospath, int *rc);

/* iPod buttons over USB; both run on the SDL event thread */
void rbpc_input_init(void);
bool rbpc_input_is_echo(int sdl_key, bool pressed);
/* Shows text without holding up the music */
void rbpc_message(const char *text);

/* Opens a file in RockboxPC's folder on the PC, or the list of iPod bodies if
 * name is NULL */
FILE * rbpc_home_file(const char *name, const char *mode);

/* Window: iPod bodies, screen-only mode, right-click menu */
#define WM_RBPC_MENU    (WM_APP + 2)    /* sent to the input window */
struct SDL_Surface;
struct SDL_Surface * rbpc_body(void);
void rbpc_window_prefs(void);
void rbpc_window_ready(void *input_window);
void rbpc_set_size(int percent);
double rbpc_fitting(double zoom);
void rbpc_keep_visible(int *x, int *y, int w, int h);
void rbpc_toggle_screen_only(void);
void rbpc_toggle_fullscreen(void);
void rbpc_step_skin(int step);
void rbpc_show_menu(void);
void rbpc_menu_command(int cmd);
void rbpc_help(void);

/* Implemented in button-sdl.c */
void rbpc_wheel(int direction);

#endif
