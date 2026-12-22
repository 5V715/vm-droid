cmake_minimum_required(VERSION 3.22)
project(vmdroid C)
add_library(vmdroid SHARED framebuffer.c)
target_include_directories(vmdroid PRIVATE ${CMAKE_SOURCE_DIR}/../../../../guest/present)
target_compile_options(vmdroid PRIVATE -O2 -Wall -Wextra -Werror)
# Phones may use 16 KB memory pages.
target_link_options(vmdroid PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(vmdroid android log)
