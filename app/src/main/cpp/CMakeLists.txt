cmake_minimum_required(VERSION 3.22.1)
project(fbarchat CXX)

add_library(fbarchat SHARED chat_hook.cpp)
target_compile_features(fbarchat PRIVATE cxx_std_17)
target_compile_options(fbarchat PRIVATE -Wall -Wextra -fvisibility=hidden -fno-exceptions -fno-rtti)
target_link_options(fbarchat PRIVATE -Wl,-z,max-page-size=16384)
