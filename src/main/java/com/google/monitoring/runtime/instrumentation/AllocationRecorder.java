/*
 * Copyright (C) 2009 Google Inc.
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

import java.lang.instrument.Instrumentation;
import java.util.Objects;

/**
 * The logic for recording allocations, called from bytecode rewritten by {@link
 * AllocationInstrumenter}.
 */
public class AllocationRecorder {
  static {
    // Sun's JVMs in 1.5.0_06 and 1.6.0{,_01} have a bug where calling
    // Instrumentation.getObjectSize() during JVM shutdown triggers a
    // JVM-crashing assert in JPLISAgent.c, so we make sure to not call it after
    // shutdown.  There can still be a race here, depending on the extent of the
    // JVM bug, but this seems to be good enough.
    // instrumentation is volatile to make sure the threads reading it (in
    // recordAllocation()) see the updated value; we could do more
    // synchronization but it's not clear that it'd be worth it, given the
    // ambiguity of the bug we're working around in the first place.
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread() {
              @Override
              public void run() {
                setInstrumentation(null);
              }
            });
  }

  // See the comment above the addShutdownHook in the static block above
  // for why this is volatile.
  private static volatile Instrumentation instrumentation = null;

  static Instrumentation getInstrumentation() {
    return instrumentation;
  }

  static void setInstrumentation(Instrumentation inst) {
    instrumentation = inst;
  }

  // Mostly because, yes, arrays are faster than collections.
  private static volatile Sampler[] additionalSamplers;

  // Protects mutations of additionalSamplers.  Reads are okay because
  // the field is volatile, so anyone who reads additionalSamplers
  // will get a consistent view of it.
  private static final Object samplerLock = new Object();

  // Used for reentrancy checks
  private static final ThreadLocal<Boolean> recordingAllocation = new ThreadLocal<Boolean>();

  /**
   * Shallow size in bytes of one instance of a class; -1 until the first instance of that class
   * is recorded. All instances of a non-array class have the same shallow size, so it is
   * measured once per class.
   */
  private static final class InstanceSize {
    volatile long bytes = -1;
  }

  // Instance sizes by class. Every thread reads this on every non-array allocation, so a read
  // must not take a lock or write shared state: even access or LRU bookkeeping would make
  // allocating threads contend. ClassValue reads are lock-free, and an entry goes away together
  // with its class.
  //
  // Since JDK 16 Instrumentation.getObjectSize is a JIT intrinsic (JDK-8253525), and calling it
  // every time is slightly faster than this lookup. The cache is for older JDKs, where the call
  // goes through JNI and is much slower.
  private static final ClassValue<InstanceSize> instanceSizes =
      new ClassValue<InstanceSize>() {
        @Override
        protected InstanceSize computeValue(Class<?> type) {
          return new InstanceSize();
        }
      };

  /**
   * Adds a {@link Sampler} that will get run <b>every time an allocation is performed from Java
   * code</b>. Use this with <b>extreme</b> judiciousness!
   *
   * @param sampler The sampler to add.
   */
  public static void addSampler(Sampler sampler) {
    synchronized (samplerLock) {
      Sampler[] samplers = additionalSamplers;
      /* create a new list of samplers from the old, adding this sampler */
      if (samplers != null) {
        Sampler[] newSamplers = new Sampler[samplers.length + 1];
        System.arraycopy(samplers, 0, newSamplers, 0, samplers.length);
        newSamplers[samplers.length] = sampler;
        additionalSamplers = newSamplers;
      } else {
        Sampler[] newSamplers = new Sampler[1];
        newSamplers[0] = sampler;
        additionalSamplers = newSamplers;
      }
    }
  }

  /**
   * Removes the given {@link Sampler}.
   *
   * @param sampler The sampler to remove.
   */
  public static void removeSampler(Sampler sampler) {
    synchronized (samplerLock) {
      Sampler[] samplers = additionalSamplers;
      int samplerCount = samplers.length;
      for (Sampler s : samplers) {
        if (s.equals(sampler)) {
          samplerCount--;
        }
      }
      Sampler[] newSamplers = new Sampler[samplerCount];
      int i = 0;
      for (Sampler s : samplers) {
        if (!s.equals(sampler)) {
          newSamplers[i++] = s;
        }
      }
      additionalSamplers = newSamplers;
    }
  }

  /**
   * Returns the size of the given object. If the object is not an array, we check the cache first,
   * and update it as necessary.
   *
   * @param obj the object.
   * @param isArray indicates if the given object is an array.
   * @param instr the instrumentation object to use for finding the object size
   * @return the size of the given object.
   */
  private static long getObjectSize(Object obj, boolean isArray, Instrumentation instr) {
    // Array sizes depend on the length, so they are never cached. The check on the class covers
    // recordAllocation(Class, Object), which does not say whether the object is an array.
    Class<?> type = obj.getClass();
    if (isArray || type.isArray()) {
      return instr.getObjectSize(obj);
    }

    // The size can only be measured on an instance, which computeValue does not get, so the
    // first allocation of each class fills it in. Racing threads store the same value.
    InstanceSize size = instanceSizes.get(type);
    long bytes = size.bytes;
    if (bytes < 0) {
      bytes = instr.getObjectSize(obj);
      size.bytes = bytes;
    }
    return bytes;
  }

  public static void recordAllocation(Class<?> cls, Object newObj) {
    // The use of replace makes calls to this method relatively ridiculously
    // expensive.
    String typename = cls.getName().replace('.', '/');
    recordAllocation(-1, typename, newObj);
  }

  /**
   * Records the allocation. This method is invoked on every allocation performed by the system.
   *
   * @param count the count of how many instances are being allocated, if an array is being
   *     allocated. If an array is not being allocated, then this value will be -1.
   * @param desc the descriptor of the class/primitive type being allocated.
   * @param newObj the new <code>Object</code> whose allocation is being recorded.
   */
  public static void recordAllocation(int count, String desc, Object newObj) {
    if (Objects.equals(recordingAllocation.get(), Boolean.TRUE)) {
      return;
    }

    recordingAllocation.set(Boolean.TRUE);

    if (count >= 0) {
      desc = desc.replace('.', '/');
    }

    // Copy value into local variable to prevent NPE that occurs when
    // instrumentation field is set to null by this class's shutdown hook
    // after another thread passed the null check but has yet to call
    // instrumentation.getObjectSize()
    // See https://github.com/google/allocation-instrumenter/issues/15
    Instrumentation instr = instrumentation;
    if (instr != null) {
      // calling getObjectSize() could be expensive,
      // so make sure we do it only once per object
      long objectSize = -1;

      Sampler[] samplers = additionalSamplers;
      if (samplers != null) {
        if (objectSize < 0) {
          objectSize = getObjectSize(newObj, (count >= 0), instr);
        }
        for (Sampler sampler : samplers) {
          sampler.sampleAllocation(count, desc, newObj, objectSize);
        }
      }
    }

    recordingAllocation.set(Boolean.FALSE);
  }
}
