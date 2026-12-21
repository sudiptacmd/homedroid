cmake_minimum_required(VERSION 3.18)
project(litertlm-server LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT DEFINED LITERTLM_INCLUDE_DIR)
  message(FATAL_ERROR "LITERTLM_INCLUDE_DIR must be set")
endif()
if(NOT DEFINED LITERTLM_LIB_PATH)
  message(FATAL_ERROR "LITERTLM_LIB_PATH must be set")
endif()
if(NOT DEFINED HTTPLIB_INCLUDE_DIR)
  message(FATAL_ERROR "HTTPLIB_INCLUDE_DIR must be set")
endif()
if(NOT DEFINED NLOHMANN_JSON_INCLUDE_DIR)
  message(FATAL_ERROR "NLOHMANN_JSON_INCLUDE_DIR must be set")
endif()

add_library(litert_lm SHARED IMPORTED)
set_target_properties(litert_lm PROPERTIES IMPORTED_LOCATION "${LITERTLM_LIB_PATH}")

add_executable(litertlm-server server.cc)
target_include_directories(litertlm-server PRIVATE
  "${LITERTLM_INCLUDE_DIR}"
  "${HTTPLIB_INCLUDE_DIR}"
  "${NLOHMANN_JSON_INCLUDE_DIR}"
)
target_compile_options(litertlm-server PRIVATE -O2 -Wall -Wextra -fPIE)
target_link_options(litertlm-server PRIVATE -pie)
target_link_libraries(litertlm-server PRIVATE litert_lm dl log)
