load("@google_bazel_common//tools/javadoc:javadoc.bzl", "javadoc_library")
load("@rules_java//java:java_import.bzl", "java_import")
load("@rules_java//java:java_library.bzl", "java_library")
load("@rules_java//java:java_single_jar.bzl", "java_single_jar")

package(default_visibility = [
    "//visibility:public",
])

filegroup(
    name = "bootstrap",
    srcs = ["Bootstrap.java.in"],
)

java_library(
    name = "verifying_class_adapter",
    srcs = ["VerifyingClassAdapter.java"],
    deps = [
        "@google_bazel_common//third_party/java/asm",
        "@google_bazel_common//third_party/java/asm:asm-commons",
    ],
)

java_library(
    name = "sampler",
    srcs = [
        "ConstructorCallback.java",
        "Sampler.java",
    ],
)

# Just for generating a full srcjar for the package
java_library(
    name = "allocation_instrumenter_all",
    srcs = glob(["*.java"]),
    deps = [
        ":compile_only_guava",
        "@google_bazel_common//third_party/java/asm",
        "@google_bazel_common//third_party/java/asm:asm-commons",
    ],
)

java_library(
    name = "allocation_instrumenter",
    srcs = [
        "AllocationClassAdapter.java",
        "AllocationInstrumenter.java",
        "AllocationMethodAdapter.java",
        "AllocationRecorder.java",
        "ConstructorInstrumenter.java",
    ],
    deps = [
        ":compile_only_guava",
        ":sampler",
        ":staticclasswriter",
        ":verifying_class_adapter",
        "@google_bazel_common//third_party/java/asm",
        "@google_bazel_common//third_party/java/asm:asm-commons",
    ],
)

javadoc_library(
    name = "javadoc",
    srcs = glob(["*.java"]),
    root_packages = ["com.google.monitoring.runtime.instrumentation"],
    deps = [":allocation_instrumenter"],
)

java_library(
    name = "staticclasswriter",
    srcs = ["StaticClassWriter.java"],
    deps = [
        "@google_bazel_common//third_party/java/asm",
    ],
)

## This generates exactly what we need from Guava, and no more.

java_single_jar(
    name = "guava_base",
    deps = [
        "@google_bazel_common//third_party/java/guava",
    ],
)

filegroup(
    name = "jarjar_guava",
    srcs = ["jarjar_guava.txt"],
)

JARJAR = "@google_bazel_common//tools/jarjar"

genrule(
    name = "guava_no_classes",
    srcs = ["guava_base.jar"],
    outs = ["guava_no_classes.jar"],
    cmd = "$(location " + JARJAR + ") process $(location :jarjar_guava) '$<' '$@'",
    tools = [
        ":jarjar_guava",
        JARJAR,
    ],
)

genrule(
    name = "guava",
    srcs = ["guava_no_classes.jar"],
    outs = ["guava.jar"],
    cmd = "JAR=$(JAVABASE)/bin/jar; $${JAR} xf $< && $${JAR} cf $@ $$(find . -type f  -regex \".*.class\" -or -regex \".*META-INF.*\")",
    toolchains = ["@bazel_tools//tools/jdk:current_host_java_runtime"],
)

java_import(
    name = "guava_import",
    jars = ["guava.jar"],
    tags = ["incomplete-deps"],
)

java_import(
    name = "compile_only_guava",
    jars = ["guava.jar"],
    neverlink = 1,
    tags = ["incomplete-deps"],
)

## end common/collect generation.
exports_files(["Bootstrap.java.in"])
