cmake_minimum_required(VERSION 3.22.1)
project(uavf_gpu_probe C)

add_library(uavf_gpu_probe SHARED uavf_gpu_probe.c)
target_compile_options(uavf_gpu_probe PRIVATE -Wall -Wextra -O2)
target_link_options(uavf_gpu_probe PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(uavf_gpu_probe android log dl)
