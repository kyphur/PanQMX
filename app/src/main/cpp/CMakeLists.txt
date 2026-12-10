cmake_minimum_required(VERSION 3.22.1)
project(ftx C)

# ft8_lib (MIT, Karlis Goba): FT8/FT4 decoder and encoder
file(GLOB FT8_SRC ft8_lib/ft8/*.c)
add_library(ftx SHARED
        ftx_jni.c
        ${FT8_SRC}
        ft8_lib/common/monitor.c
        ft8_lib/fft/kiss_fft.c
        ft8_lib/fft/kiss_fftr.c)
target_include_directories(ftx PRIVATE ft8_lib)
target_compile_definitions(ftx PRIVATE HAVE_STPCPY)
target_compile_options(ftx PRIVATE -O3 -Wno-unused-parameter)
target_link_libraries(ftx m log)
