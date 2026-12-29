The Allocation Instrumenter is a Java agent written using the
[java.lang.instrument][] API and [ASM][]. Each allocation in your Java program
is instrumented; a user-defined callback is invoked on each allocation.

## How to get it

The [latest release][] is available from [Maven Central][].

## Basic usage

In order to write your own allocation tracking code, you have to implement the
`Sampler` interface and pass an instance of that to
`AllocationRecorder.addSampler()`:

```java
AllocationRecorder.addSampler(new Sampler() {
  public void sampleAllocation(int count, String desc, Object newObj, long size) {
    System.out.println("I just allocated the object " + newObj +
      " of type " + desc + " whose size is " + size);
    if (count != -1) { System.out.println("It's an array of size " + count); }
  }
});
```

You can also use the allocation instrumenter to instrument constructors of
particular classes. You do this by instantiating a `ConstructorCallback` and
passing it to `ConstructorInstrumenter.instrumentClass()`:

```java
try {
  ConstructorInstrumenter.instrumentClass(
      Thread.class, new ConstructorCallback<Thread>() {
        @Override public void sample(Thread t) {
          System.out.println("Instantiating a thread");
        }
      });
} catch (UnmodifiableClassException e) {
  System.out.println("Class cannot be modified");
}
```

For more information on how to get or use the allocation instrumenter, see
[Getting Started][].

## Allocations that JIT intrinsics can hide

The allocation instrumenter reports allocations through callbacks that it adds
to the bytecode. For some JDK methods HotSpot's JIT compiler does not run the
bytecode at all: it replaces a call to the method with built-in machine code,
called an intrinsic. A callback inside such a method then never runs, and the
sampler misses the allocation. This happens only in code the JIT has
optimized, so allocations by the same method can be reported in one place and
missed in another.

Examples are object arrays copied by `Arrays.copyOf` and the array that backs
a `String` made by `String.concat`. To have them reported, turn the intrinsics
off when starting the JVM. The options belong to HotSpot's C2 compiler, which
the default server VM has:

```shell
java -XX:+UnlockDiagnosticVMOptions \
    -XX:DisableIntrinsic=_copyOf,_copyOfRange,_allocateUninitializedArray,_toBytesStringU \
    -javaagent:path/to/java-allocation-instrumenter.jar ...
```

[IntrinsicAllocationTest][] describes the known cases.

[java.lang.instrument]: https://docs.oracle.com/en/java/javase/27/docs/api/java.instrument/java/lang/instrument/package-summary.html
[ASM]: https://asm.ow2.io/
[latest release]: https://github.com/google/allocation-instrumenter/releases/latest
[Maven Central]: https://central.sonatype.com/artifact/com.google.code.java-allocation-instrumenter/java-allocation-instrumenter
[Getting Started]: https://github.com/google/allocation-instrumenter/wiki
[IntrinsicAllocationTest]: src/test/java/com/google/monitoring/runtime/instrumentation/IntrinsicAllocationTest.java
