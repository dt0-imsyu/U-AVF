// SPDX-License-Identifier: Apache-2.0
// Exercise windowed Mesa Zink OpenGL over X11/GLX and Android AHB presentation.
#define _POSIX_C_SOURCE 200809L
#define GL_GLEXT_PROTOTYPES
#define GLX_GLXEXT_PROTOTYPES
#include <X11/Xlib.h>
#include <X11/Xutil.h>
#include <GL/gl.h>
#include <GL/glext.h>
#include <GL/glx.h>
#include <GL/glxext.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

static double monotonic_seconds(void)
{
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (double)now.tv_sec + (double)now.tv_nsec * 1e-9;
}

static GLuint compile_shader(GLenum stage, const char *source)
{
    GLuint shader = glCreateShader(stage);
    if (!shader) return 0;
    glShaderSource(shader, 1, &source, NULL);
    glCompileShader(shader);
    GLint ok = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (ok) return shader;
    char log[512] = {0};
    glGetShaderInfoLog(shader, sizeof(log), NULL, log);
    fprintf(stderr, "Zink X11 shader compile failed: %s\n", log);
    glDeleteShader(shader);
    return 0;
}

int main(int argc, char **argv)
{
    setvbuf(stdout, NULL, _IOLBF, 0);
    const int width = argc > 1 ? atoi(argv[1]) : 1920;
    const int height = argc > 2 ? atoi(argv[2]) : 1200;
    const int frames = argc > 3 ? atoi(argv[3]) : 60;

    Display *display = XOpenDisplay(NULL);
    if (!display) {
        fputs("MALIBRIDGE_ZINK_X11_FAIL stage=XOpenDisplay\n", stderr);
        return 1;
    }

    int screen = DefaultScreen(display);
    const int fb_attrs[] = {
        GLX_X_RENDERABLE, True,
        GLX_DRAWABLE_TYPE, GLX_WINDOW_BIT,
        GLX_RENDER_TYPE, GLX_RGBA_BIT,
        GLX_X_VISUAL_TYPE, GLX_TRUE_COLOR,
        GLX_RED_SIZE, 8,
        GLX_GREEN_SIZE, 8,
        GLX_BLUE_SIZE, 8,
        GLX_ALPHA_SIZE, 8,
        GLX_DOUBLEBUFFER, True,
        None,
    };
    int fb_count = 0;
    GLXFBConfig *configs = glXChooseFBConfig(display, screen, fb_attrs, &fb_count);
    if (!configs || fb_count <= 0) {
        fputs("MALIBRIDGE_ZINK_X11_FAIL stage=glXChooseFBConfig\n", stderr);
        XCloseDisplay(display);
        return 1;
    }
    GLXFBConfig fb_config = configs[0];
    XVisualInfo *visual = glXGetVisualFromFBConfig(display, fb_config);
    XFree(configs);
    if (!visual) {
        fputs("MALIBRIDGE_ZINK_X11_FAIL stage=glXGetVisualFromFBConfig\n", stderr);
        XCloseDisplay(display);
        return 1;
    }

    Window root = RootWindow(display, visual->screen);
    Colormap colormap = XCreateColormap(display, root, visual->visual, AllocNone);
    XSetWindowAttributes swa = {
        .colormap = colormap,
        .event_mask = StructureNotifyMask,
    };
    Window window = XCreateWindow(display, root, 0, 0, (unsigned)width, (unsigned)height, 0,
                                  visual->depth, InputOutput, visual->visual,
                                  CWColormap | CWEventMask, &swa);
    XFree(visual);
    if (!window) {
        fputs("MALIBRIDGE_ZINK_X11_FAIL stage=XCreateWindow\n", stderr);
        XFreeColormap(display, colormap);
        XCloseDisplay(display);
        return 1;
    }
    XStoreName(display, window, "U-AVF Zink X11");
    XMapRaised(display, window);
    XSync(display, False);

    PFNGLXCREATECONTEXTATTRIBSARBPROC create_context_attribs =
        (PFNGLXCREATECONTEXTATTRIBSARBPROC)glXGetProcAddressARB((const GLubyte *)"glXCreateContextAttribsARB");
    GLXContext context = NULL;
    if (create_context_attribs) {
        const int ctx_attrs[] = {
            GLX_CONTEXT_MAJOR_VERSION_ARB, 3,
            GLX_CONTEXT_MINOR_VERSION_ARB, 3,
            GLX_CONTEXT_PROFILE_MASK_ARB, GLX_CONTEXT_CORE_PROFILE_BIT_ARB,
            None,
        };
        context = create_context_attribs(display, fb_config, NULL, True, ctx_attrs);
    }
    if (!context) context = glXCreateNewContext(display, fb_config, GLX_RGBA_TYPE, NULL, True);
    if (!context || !glXMakeCurrent(display, window, context)) {
        fputs("MALIBRIDGE_ZINK_X11_FAIL stage=glXMakeCurrent\n", stderr);
        if (context) glXDestroyContext(display, context);
        XDestroyWindow(display, window);
        XFreeColormap(display, colormap);
        XCloseDisplay(display);
        return 1;
    }

    const char *renderer = (const char *)glGetString(GL_RENDERER);
    printf("MALIBRIDGE_ZINK_X11_RENDERER=%s\n", renderer ? renderer : "missing");
    if (!renderer || !strstr(renderer, "zink") || !strstr(renderer, "Mali")) {
        fputs("MALIBRIDGE_ZINK_X11_FAIL stage=renderer\n", stderr);
        glXMakeCurrent(display, None, NULL);
        glXDestroyContext(display, context);
        XDestroyWindow(display, window);
        XFreeColormap(display, colormap);
        XCloseDisplay(display);
        return 1;
    }

    GLuint vs = compile_shader(GL_VERTEX_SHADER,
        "#version 330\n"
        "layout(location=0) in vec2 point;\n"
        "uniform float shift;\n"
        "void main(){gl_Position=vec4(point.x + shift, point.y, 0.0, 1.0);}");
    GLuint fs = compile_shader(GL_FRAGMENT_SHADER,
        "#version 330\n"
        "uniform vec3 tint;\n"
        "out vec4 color;\n"
        "void main(){color=vec4(tint, 1.0);}");
    GLuint program = glCreateProgram();
    if (!vs || !fs || !program) return 1;
    glAttachShader(program, vs);
    glAttachShader(program, fs);
    glLinkProgram(program);
    GLint linked = 0;
    glGetProgramiv(program, GL_LINK_STATUS, &linked);
    if (!linked) {
        char log[512] = {0};
        glGetProgramInfoLog(program, sizeof(log), NULL, log);
        fprintf(stderr, "Zink X11 program link failed: %s\n", log);
        return 1;
    }

    const GLfloat triangle[] = {-0.5f, -0.5f, 0.5f, -0.5f, 0.0f, 0.5f};
    GLuint array = 0, buffer = 0;
    glGenVertexArrays(1, &array);
    glBindVertexArray(array);
    glGenBuffers(1, &buffer);
    glBindBuffer(GL_ARRAY_BUFFER, buffer);
    glBufferData(GL_ARRAY_BUFFER, sizeof(triangle), triangle, GL_STATIC_DRAW);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, NULL);
    glEnableVertexAttribArray(0);
    glUseProgram(program);
    GLint shift_loc = glGetUniformLocation(program, "shift");
    GLint tint_loc = glGetUniformLocation(program, "tint");

    double start = monotonic_seconds();
    for (int frame = 0; frame < frames; ++frame) {
        float phase = (float)frame / (float)(frames > 1 ? frames - 1 : 1);
        float shift = -0.35f + 0.70f * phase;
        glViewport(0, 0, width, height);
        glClearColor(0.05f, 0.08f, 0.14f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        glUniform1f(shift_loc, shift);
        glUniform3f(tint_loc, frame % 2 == 0 ? 0.15f : 0.90f, frame % 2 == 0 ? 0.90f : 0.45f, 0.25f);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glXSwapBuffers(display, window);
    }
    glFinish();
    double elapsed = monotonic_seconds() - start;
    GLenum gl_error = glGetError();
    printf("MALIBRIDGE_ZINK_X11_FRAMES=%d elapsed=%.6f submit_fps=%.3f gl_error=0x%x\n",
           frames, elapsed, elapsed > 0 ? (double)frames / elapsed : 0.0, gl_error);

    sleep(2);
    glDeleteBuffers(1, &buffer);
    glDeleteVertexArrays(1, &array);
    glDeleteProgram(program);
    glDeleteShader(vs);
    glDeleteShader(fs);
    glXMakeCurrent(display, None, NULL);
    glXDestroyContext(display, context);
    XDestroyWindow(display, window);
    XFreeColormap(display, colormap);
    XCloseDisplay(display);
    if (gl_error != GL_NO_ERROR) return 1;
    puts("MALIBRIDGE_ZINK_X11_PASS");
    return 0;
}
