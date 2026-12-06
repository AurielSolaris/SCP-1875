cmake_minimum_required(VERSION 3.20)
project(scp1875_inference LANGUAGES CXX)

find_package(Threads REQUIRED)
find_package(PkgConfig REQUIRED)
pkg_check_modules(PCRE2 REQUIRED IMPORTED_TARGET libpcre2-8)
find_package(nlohmann_json CONFIG REQUIRED)
find_package(JNI REQUIRED COMPONENTS JVM)

add_library(scp_inference STATIC src/Gguf.cpp src/Cpu.cpp src/Tokenizer.cpp src/Runtime.cpp)
set_target_properties(scp_inference PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_compile_features(scp_inference PUBLIC cxx_std_20)
target_include_directories(scp_inference PUBLIC include PRIVATE src)
target_link_libraries(scp_inference PRIVATE Threads::Threads PkgConfig::PCRE2 nlohmann_json::nlohmann_json)
if(CMAKE_CXX_COMPILER_ID MATCHES "GNU|Clang")
    target_compile_options(scp_inference PRIVATE -Wall -Wextra -Wpedantic)
endif()

add_library(chessception_inference SHARED jni/NativeInference.cpp)
target_include_directories(chessception_inference PRIVATE ${JNI_INCLUDE_DIRS})
target_link_libraries(chessception_inference PRIVATE scp_inference)

add_executable(scp-infer src/Cli.cpp)
target_link_libraries(scp-infer PRIVATE scp_inference nlohmann_json::nlohmann_json)

include(CTest)
if(BUILD_TESTING)
    add_executable(inference_tests tests/InferenceTests.cpp)
    target_include_directories(inference_tests PRIVATE src)
    target_link_libraries(inference_tests PRIVATE scp_inference nlohmann_json::nlohmann_json)
    add_test(NAME native_inference_primitives COMMAND inference_tests)
    find_package(Python3 COMPONENTS Interpreter QUIET)
    if(Python3_Interpreter_FOUND)
        add_test(NAME native_transformer_reference COMMAND "${Python3_EXECUTABLE}"
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/transformer_fixture.py"
            --cli $<TARGET_FILE:scp-infer> --model "${CMAKE_CURRENT_BINARY_DIR}/test-granite.gguf")
    endif()
endif()
