#!/usr/bin/env python3
"""Verify an actual Mesa render with pixel readback, independently of capture."""
import ctypes as c
import json
import sys

EGL_NONE = 0x3038
EGL_PLATFORM_SURFACELESS_MESA = 0x31DD
EGL_OPENGL_API = 0x30A2
EGL_PBUFFER_BIT = 0x0001
EGL_OPENGL_BIT = 0x0008
GL_RENDERER = 0x1F01
Color = c.c_ubyte * 4
Pointer = c.c_void_p
Ints = c.POINTER(c.c_int)


def bind(lib, name, returns, *args):
    function = getattr(lib, name)
    function.restype = returns
    function.argtypes = args
    return function


def attributes(*values):
    return (c.c_int * (len(values) + 1))(*values, EGL_NONE)


def verify(use_x11=False):
    egl = c.CDLL("libEGL.so.1")
    gl = c.CDLL("libGL.so.1")
    if use_x11:
        display = bind(egl, "eglGetDisplay", Pointer, Pointer)(None)
    else:
        get_display = bind(egl, "eglGetPlatformDisplay", Pointer, c.c_uint, Pointer, Pointer)
        display = get_display(EGL_PLATFORM_SURFACELESS_MESA, None, None)
    initialize = bind(egl, "eglInitialize", c.c_uint, Pointer, Ints, Ints)
    if not display or not initialize(display, None, None):
        raise RuntimeError("EGL_INITIALIZE_FAILED")

    terminate = bind(egl, "eglTerminate", c.c_uint, Pointer)
    make_current = bind(egl, "eglMakeCurrent", c.c_uint, Pointer, Pointer, Pointer, Pointer)
    destroy_context = bind(egl, "eglDestroyContext", c.c_uint, Pointer, Pointer)
    destroy_surface = bind(egl, "eglDestroySurface", c.c_uint, Pointer, Pointer)
    context = surface = None
    try:
        choose = bind(egl, "eglChooseConfig", c.c_uint, Pointer, Ints, c.POINTER(Pointer), c.c_int, Ints)
        config, count = Pointer(), c.c_int()
        # RGBA8 is required so both the alpha value and channel order can be verified.
        config_attrs = attributes(0x3033, EGL_PBUFFER_BIT, 0x3040, EGL_OPENGL_BIT,
                                  0x3024, 8, 0x3023, 8, 0x3022, 8, 0x3021, 8)
        if not choose(display, config_attrs, c.byref(config), 1, c.byref(count)) or count.value != 1:
            raise RuntimeError("EGL_RGBA8_CONFIG_MISSING")
        if not bind(egl, "eglBindAPI", c.c_uint, c.c_uint)(EGL_OPENGL_API):
            raise RuntimeError("EGL_OPENGL_BIND_FAILED")
        surface = bind(egl, "eglCreatePbufferSurface", Pointer, Pointer, Pointer, Ints)(
            display, config, attributes(0x3057, 2, 0x3056, 2))
        context = bind(egl, "eglCreateContext", Pointer, Pointer, Pointer, Pointer, Ints)(
            display, config, None, attributes())
        if not surface or not context or not make_current(display, surface, surface, context):
            raise RuntimeError("EGL_MAKE_CURRENT_FAILED")

        renderer = bind(gl, "glGetString", c.c_char_p, c.c_uint)(GL_RENDERER)
        if not renderer:
            raise RuntimeError("GL_RENDERER_UNAVAILABLE")
        clear = bind(gl, "glClear", None, c.c_uint)
        bind(gl, "glViewport", None, c.c_int, c.c_int, c.c_int, c.c_int)(0, 0, 2, 2)
        bind(gl, "glDisable", None, c.c_uint)(0x0BD0)  # GL_DITHER
        begin = bind(gl, "glBegin", None, c.c_uint)
        end = bind(gl, "glEnd", None)
        color = bind(gl, "glColor4ub", None, *([c.c_ubyte] * 4))
        vertex = bind(gl, "glVertex2f", None, c.c_float, c.c_float)
        read = bind(gl, "glReadPixels", None, c.c_int, c.c_int, c.c_int, c.c_int, c.c_uint, c.c_uint, Pointer)
        error = bind(gl, "glGetError", c.c_uint)
        pixel = Color()
        # Two triangle colours avoid accepting an unchanged or zeroed framebuffer.
        for expected in ((19, 113, 227, 255), (211, 37, 83, 255)):
            clear(0x4000)  # GL_COLOR_BUFFER_BIT
            begin(0x0004)  # GL_TRIANGLES
            color(*expected)
            for x, y in ((-1, -1), (3, -1), (-1, 3)):
                vertex(x, y)
            end()
            read(0, 0, 1, 1, 0x1908, 0x1401, pixel)  # GL_RGBA / GL_UNSIGNED_BYTE
            if error() or tuple(pixel) != expected:
                raise RuntimeError("GL_PIXEL_READBACK_MISMATCH")
        name = renderer.decode("utf-8", "replace")[:128]
        return {"renderer": name, "pixel_readback": True}
    finally:
        if context:
            make_current(display, None, None, None)
            destroy_context(display, context)
        if surface:
            destroy_surface(display, surface)
        terminate(display)


if __name__ == "__main__":
    if sys.argv[1:] not in ([], ["--x11"], ["--require-llvmpipe"], ["--require-softpipe"]):
        raise SystemExit("Usage: uavf-renderer-proof.py [--x11|--require-llvmpipe|--require-softpipe]")
    try:
        proof = verify(use_x11="--x11" in sys.argv[1:])
        if "--require-llvmpipe" in sys.argv[1:] and not proof["renderer"].lower().startswith("llvmpipe"):
            raise RuntimeError("LLVMPIPE_RENDERER_MISMATCH")
        if "--require-softpipe" in sys.argv[1:] and not proof["renderer"].lower().startswith("softpipe"):
            raise RuntimeError("SOFTPIPE_RENDERER_MISMATCH")
        print(json.dumps(proof))
    except (OSError, RuntimeError) as error:
        print(str(error), file=sys.stderr)
        raise SystemExit(1)
