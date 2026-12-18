cmake_minimum_required(VERSION 3.22.1)
project(lame)

# Fuentes de LAME descargadas en Herramientas/ (no se copian al proyecto).
set(LAME_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../Herramientas/lame/lame-3.100")

add_library(lame SHARED
    lame_jni.c
    ${LAME_DIR}/libmp3lame/VbrTag.c
    ${LAME_DIR}/libmp3lame/bitstream.c
    ${LAME_DIR}/libmp3lame/encoder.c
    ${LAME_DIR}/libmp3lame/fft.c
    ${LAME_DIR}/libmp3lame/gain_analysis.c
    ${LAME_DIR}/libmp3lame/id3tag.c
    ${LAME_DIR}/libmp3lame/lame.c
    ${LAME_DIR}/libmp3lame/mpglib_interface.c
    ${LAME_DIR}/libmp3lame/newmdct.c
    ${LAME_DIR}/libmp3lame/presets.c
    ${LAME_DIR}/libmp3lame/psymodel.c
    ${LAME_DIR}/libmp3lame/quantize.c
    ${LAME_DIR}/libmp3lame/quantize_pvt.c
    ${LAME_DIR}/libmp3lame/reservoir.c
    ${LAME_DIR}/libmp3lame/set_get.c
    ${LAME_DIR}/libmp3lame/tables.c
    ${LAME_DIR}/libmp3lame/takehiro.c
    ${LAME_DIR}/libmp3lame/util.c
    ${LAME_DIR}/libmp3lame/vbrquantize.c
    ${LAME_DIR}/libmp3lame/version.c
    ${LAME_DIR}/mpglib/common.c
    ${LAME_DIR}/mpglib/dct64_i386.c
    ${LAME_DIR}/mpglib/decode_i386.c
    ${LAME_DIR}/mpglib/interface.c
    ${LAME_DIR}/mpglib/layer1.c
    ${LAME_DIR}/mpglib/layer2.c
    ${LAME_DIR}/mpglib/layer3.c
    ${LAME_DIR}/mpglib/tabinit.c
)

target_include_directories(lame PRIVATE
    ${LAME_DIR}/include
    ${LAME_DIR}/libmp3lame
    ${LAME_DIR}/mpglib
)

target_compile_definitions(lame PRIVATE
    STDC_HEADERS
    HAVE_ERRNO_H
    HAVE_FCNTL_H
    HAVE_LIMITS_H
    HAVE_STDINT_H
    HAVE_INTTYPES_H
    HAVE_STRCHR
    HAVE_MEMCPY
    # Normalmente vienen de config.h (generado por autotools); aquí no se usa.
    ieee754_float32_t=float
)

target_compile_options(lame PRIVATE -O2 -ffast-math -fPIC -w)

target_link_libraries(lame log m)
