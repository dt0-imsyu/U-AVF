// SPDX-License-Identifier: Apache-2.0
// Exercise Mesa and the Vulkan loader with a headless OpenGL draw and readback.
#define _POSIX_C_SOURCE 200809L
#define GL_GLEXT_PROTOTYPES
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GL/gl.h>
#include <GL/glext.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static GLuint compile_shader(GLenum stage, const char *source)
{
    GLuint shader = glCreateShader(stage);
    if (!shader) return 0;
    glShaderSource(shader, 1, &source, NULL);
    glCompileShader(shader);
    GLint ok;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (ok) return shader;
    char log[512] = {0};
    glGetShaderInfoLog(shader, sizeof(log), NULL, log);
    fprintf(stderr, "Zink shader compile failed: %s\n", log);
    glDeleteShader(shader);
    return 0;
}

static bool draw(void)
{
    GLuint vs = compile_shader(GL_VERTEX_SHADER,
        "#version 330\nlayout(location=0) in vec2 point; void main(){gl_Position=vec4(point,0,1);}");
    GLuint fs = compile_shader(GL_FRAGMENT_SHADER,
        "#version 330\nout vec4 color; void main(){color=vec4(0,1,0,1);}");
    GLuint program = glCreateProgram();
    GLuint array = 0, buffer = 0;
    bool pass = false;
    if (!vs || !fs || !program) goto end;
    glAttachShader(program, vs);
    glAttachShader(program, fs);
    glLinkProgram(program);
    GLint linked;
    glGetProgramiv(program, GL_LINK_STATUS, &linked);
    if (!linked) {
        char log[512] = {0};
        glGetProgramInfoLog(program, sizeof(log), NULL, log);
        fprintf(stderr, "Zink program link failed: %s\n", log);
        goto end;
    }

    const GLfloat triangle[] = {-1, -1, 1, -1, -1, 1};
    glGenVertexArrays(1, &array);
    glBindVertexArray(array);
    glGenBuffers(1, &buffer);
    glBindBuffer(GL_ARRAY_BUFFER, buffer);
    glBufferData(GL_ARRAY_BUFFER, sizeof(triangle), triangle, GL_STATIC_DRAW);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, NULL);
    glEnableVertexAttribArray(0);
    glUseProgram(program);
    glViewport(0, 0, 32, 32);
    glClearColor(1, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    glDrawArrays(GL_TRIANGLES, 0, 3);

    unsigned char inside[4] = {0}, outside[4] = {0};
    glReadPixels(4, 4, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, inside);
    glReadPixels(28, 28, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, outside);
    const unsigned char green[] = {0, 255, 0, 255}, red[] = {255, 0, 0, 255};
    GLenum error = glGetError();
    pass = error == GL_NO_ERROR && !memcmp(inside, green, sizeof(green)) &&
           !memcmp(outside, red, sizeof(red));
    printf("MALIBRIDGE_ZINK_PIXELS=%s inside=%u,%u,%u,%u outside=%u,%u,%u,%u gl_error=0x%x\n",
        pass ? "PASS" : "FAIL", inside[0], inside[1], inside[2], inside[3],
        outside[0], outside[1], outside[2], outside[3], error);
end:
    glDeleteBuffers(1, &buffer);
    glDeleteVertexArrays(1, &array);
    if (program) glDeleteProgram(program);
    if (vs) glDeleteShader(vs);
    if (fs) glDeleteShader(fs);
    return pass;
}

int main(void)
{
    setvbuf(stdout, NULL, _IOLBF, 0);
    const EGLint config_attributes[] = {
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE,
    };
    const EGLint surface_attributes[] = {EGL_WIDTH, 32, EGL_HEIGHT, 32, EGL_NONE};
    const EGLint context_attributes[] = {EGL_CONTEXT_MAJOR_VERSION, 3, EGL_CONTEXT_MINOR_VERSION, 3,
        EGL_CONTEXT_OPENGL_PROFILE_MASK, EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT, EGL_NONE};
    EGLDisplay display = eglGetPlatformDisplay(EGL_PLATFORM_SURFACELESS_MESA, EGL_DEFAULT_DISPLAY, NULL);
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    EGLConfig config;
    EGLint count = 0;
    const char *stage = "eglInitialize";
    bool initialized = display != EGL_NO_DISPLAY && eglInitialize(display, NULL, NULL);
    bool pass = false;
    if (!initialized) goto end;
    stage = "eglChooseConfig";
    if (!eglChooseConfig(display, config_attributes, &config, 1, &count) || count != 1) goto end;
    stage = "eglBindAPI";
    if (!eglBindAPI(EGL_OPENGL_API)) goto end;
    stage = "eglCreatePbufferSurface";
    surface = eglCreatePbufferSurface(display, config, surface_attributes);
    if (surface == EGL_NO_SURFACE) goto end;
    stage = "eglCreateContext";
    context = eglCreateContext(display, config, EGL_NO_CONTEXT, context_attributes);
    if (context == EGL_NO_CONTEXT) goto end;
    stage = "eglMakeCurrent";
    if (!eglMakeCurrent(display, surface, surface, context)) goto end;
    stage = "renderer";
    const char *renderer = (const char *)glGetString(GL_RENDERER);
    printf("MALIBRIDGE_ZINK_RENDERER=%s\n", renderer ? renderer : "missing");
    if (!renderer || !strstr(renderer, "zink") || !strstr(renderer, "Mali")) goto end;
    stage = "draw";
    pass = draw();
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
end:
    if (!pass) fprintf(stderr, "MALIBRIDGE_ZINK_FAIL stage=%s egl_error=0x%x\n", stage, eglGetError());
    if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
    if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
    if (initialized) eglTerminate(display);
    return pass ? EXIT_SUCCESS : EXIT_FAILURE;
}
