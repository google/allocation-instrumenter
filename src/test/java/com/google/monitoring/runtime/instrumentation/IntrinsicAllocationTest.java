/*
 * Copyright (C) 2026 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.monitoring.runtime.instrumentation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Tests that arrays allocated by HotSpot JIT intrinsics are reported once those intrinsics are
 * turned off.
 *
 * <p>The agent reports an allocation through a callback that it adds to the bytecode that
 * allocates. HotSpot can replace a call to a JDK method with machine code of its own, an
 * intrinsic, instead of running the method's bytecode. If the only callback for an allocation is
 * inside the method body that HotSpot bypasses, the sampler misses that allocation. A call that
 * is not replaced, for example in code that has not been compiled yet, is still reported, so the
 * same method can be reported for some calls and missed for others. An intrinsic whose callback
 * the agent adds at the call site, such as an array's {@code clone()} or {@code
 * Array.newInstance}, is not affected.
 *
 * <p>The cases that ordinary code runs into, by the name of the intrinsic. The list is not
 * complete: the temporary arrays of {@code Arrays.sort} on JDK 25 ({@code _arrayPartition}) and
 * the results of the incubating Vector API are allocated by intrinsics too. Those intrinsics
 * exist only in some JDK versions, and JDK 17 and later refuse to start when asked to disable a
 * name they do not know, so they are left out of the options below.
 *
 * <ul>
 *   <li>{@code _copyOf}: {@code Arrays.copyOf} on an array of objects, which is also how an {@code
 *       ArrayList} resizes its backing array and how {@code toArray()} copies.
 *   <li>{@code _copyOfRange}: {@code Arrays.copyOfRange} on an array of objects.
 *   <li>{@code _allocateUninitializedArray}: the array that backs a String made by {@code
 *       String.concat}, by {@code String.join}, or by the {@code +} operator in code compiled for
 *       Java 9 or later. Code compiled for Java 8 concatenates with a {@code StringBuilder}, which
 *       is reported.
 *   <li>{@code _toBytesStringU}: the array that backs a String made from a {@code char[]} that
 *       has characters outside Latin-1.
 * </ul>
 *
 * <p>JDK 8 does not have the two String intrinsics, and which library methods reach them differs
 * between JDK versions: on JDK 11 the {@code +} operator uses {@code
 * _allocateUninitializedArray} and {@code String.concat} does not.
 *
 * <p>Copies of primitive arrays and {@code StringBuilder.toString()} are reported either way.
 *
 * <p>This test runs with the JVM options that turn these intrinsics off, so that the JVM runs the
 * instrumented Java code of the methods instead:
 *
 * <pre>
 * -XX:+UnlockDiagnosticVMOptions
 * -XX:DisableIntrinsic=_copyOf,_copyOfRange,_allocateUninitializedArray,_toBytesStringU
 * </pre>
 *
 * <p>Without them every test here fails on JDK 17, 21 and 25: once the loops below are compiled,
 * most or all of the arrays get no callback. On JDK 11 all but {@code stringConcat} fail, and on
 * JDK 8 the object-array tests fail. Each test warms its loop up first so that a missing callback
 * would show; with the options the result does not depend on what has been compiled.
 *
 * <p>The options are diagnostic options of HotSpot's C2 compiler. A JVM without it, such as the
 * Java 8 client VM, may not accept them.
 *
 * <p>If this test fails on a new JDK, an intrinsic that allocates was probably added or renamed
 * there, and the options here and in the README need to follow.
 */
@RunWith(JUnit4.class)
public class IntrinsicAllocationTest {
  private static final int WARM_UP_ALLOCATIONS = 400_000;
  private static final int COUNTED_ALLOCATIONS = 100_000;
  private static final int MAX_LENGTH = 128;

  private interface Allocation {
    Object allocate(int i);
  }

  // What javac emits for (String + int) in code compiled for Java 9 or later, or null on Java 8.
  // The tests are compiled for Java 8, where + is a StringBuilder chain, so the call site is
  // built by hand. It is a constant so that the JIT compiler can inline it like the real thing.
  private static final MethodHandle STRING_PLUS_INT = stringPlusInt();

  private static MethodHandle stringPlusInt() {
    try {
      Class<?> factory = Class.forName("java.lang.invoke.StringConcatFactory");
      CallSite callSite =
          (CallSite)
              factory
                  .getMethod(
                      "makeConcatWithConstants",
                      MethodHandles.Lookup.class,
                      String.class,
                      MethodType.class,
                      String.class,
                      Object[].class)
                  .invoke(
                      null,
                      MethodHandles.lookup(),
                      "concat",
                      MethodType.methodType(String.class, String.class, int.class),
                      "\u0001\u0001",
                      new Object[0]);
      return callSite.dynamicInvoker();
    } catch (ClassNotFoundException e) {
      return null;
    } catch (ReflectiveOperationException e) {
      throw new LinkageError("cannot link a String concatenation call site", e);
    }
  }

  // Callbacks for arrays, by array length. Each test allocates arrays of a length that nothing
  // else in it uses.
  private final int[] callbacksByLength = new int[MAX_LENGTH];
  private Thread testThread;
  private boolean counting;
  // Holds each result, so that the JIT compiler cannot drop the allocation.
  private Object lastAllocated;

  private final Sampler sampler =
      new Sampler() {
        @Override
        public void sampleAllocation(int count, String desc, Object newObj, long size) {
          if (counting && count >= 0 && count < MAX_LENGTH && Thread.currentThread() == testThread) {
            callbacksByLength[count]++;
          }
        }
      };

  @Before
  public void addSampler() {
    testThread = Thread.currentThread();
    AllocationRecorder.addSampler(sampler);
  }

  @After
  public void removeSampler() {
    AllocationRecorder.removeSampler(sampler);
  }

  @Test
  public void copyOfObjectArray() {
    final Object[] source = new Object[MAX_LENGTH];
    assertAllReported(37, i -> Arrays.copyOf(source, 37));
  }

  @Test
  public void copyOfTypedArray() {
    final String[] source = new String[MAX_LENGTH];
    assertAllReported(39, i -> Arrays.copyOf(source, 39));
  }

  @Test
  public void copyOfRange() {
    final Object[] source = new Object[MAX_LENGTH];
    assertAllReported(41, i -> Arrays.copyOfRange(source, 0, 41));
  }

  @Test
  public void toArray() {
    final List<Object> list = new ArrayList<Object>(Arrays.asList(new Object[43]));
    assertAllReported(43, i -> list.toArray());
  }

  @Test
  public void stringConcat() {
    final String prefix = new String(nonLatin1Chars(50));
    final String[] suffixes = new String[900];
    for (int i = 0; i < suffixes.length; i++) {
      suffixes[i] = Integer.toString(100 + i);
    }
    assertAllReported(backingArrayLength(53), i -> prefix.concat(suffixes[i % suffixes.length]));
  }

  @Test
  public void stringPlusOperator() {
    assumeTrue("needs Java 9 or later", STRING_PLUS_INT != null);
    final String prefix = new String(nonLatin1Chars(50));
    assertAllReported(
        backingArrayLength(53),
        i -> {
          try {
            return (String) STRING_PLUS_INT.invokeExact(prefix, 100 + i % 900);
          } catch (Throwable t) {
            throw new AssertionError(t);
          }
        });
  }

  @Test
  public void stringFromNonLatin1Chars() {
    final char[] chars = nonLatin1Chars(45);
    assertAllReported(backingArrayLength(45), i -> new String(chars));
  }

  private static char[] nonLatin1Chars(int length) {
    char[] chars = new char[length];
    Arrays.fill(chars, '\u0142');
    return chars;
  }

  /**
   * Returns the length of the array that backs a String of the given length that has characters
   * outside Latin-1. Such a String has a known layout whether or not the JVM compacts Strings:
   * two bytes per character on Java 9 and later, a {@code char[]} on Java 8.
   */
  private static int backingArrayLength(int stringLength) {
    boolean java8 = System.getProperty("java.specification.version").startsWith("1.");
    return java8 ? stringLength : 2 * stringLength;
  }

  private void assertAllReported(int length, Allocation allocation) {
    for (int i = 0; i < WARM_UP_ALLOCATIONS; i++) {
      lastAllocated = allocation.allocate(i);
    }
    callbacksByLength[length] = 0;
    counting = true;
    for (int i = 0; i < COUNTED_ALLOCATIONS; i++) {
      lastAllocated = allocation.allocate(i);
    }
    counting = false;
    assertEquals(COUNTED_ALLOCATIONS, callbacksByLength[length]);
  }
}
