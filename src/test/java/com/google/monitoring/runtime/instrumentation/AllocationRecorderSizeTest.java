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
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Tests the object sizes that {@link AllocationRecorder} reports to samplers. */
@RunWith(JUnit4.class)
public class AllocationRecorderSizeTest {
  private static final int THREADS = 4;
  private static final int ALLOCATIONS_PER_THREAD = 1000;

  static class Small {
    int a;
  }

  static class Large {
    long a;
    long b;
    long c;
    long d;
    long e;
    long f;
    long g;
    long h;
  }

  private final Queue<Long> smallSizes = new ConcurrentLinkedQueue<Long>();
  private final Queue<Long> largeSizes = new ConcurrentLinkedQueue<Long>();
  // Sizes of long arrays, by how the allocation was reported.
  private final Queue<Long> instrumentedArraySizes = new ConcurrentLinkedQueue<Long>();
  private final Queue<Long> manualArraySizes = new ConcurrentLinkedQueue<Long>();

  private final Sampler sampler =
      new Sampler() {
        @Override
        public void sampleAllocation(int count, String desc, Object newObj, long size) {
          if (newObj instanceof Small) {
            smallSizes.add(size);
          } else if (newObj instanceof Large) {
            largeSizes.add(size);
          } else if (newObj instanceof long[]) {
            (count >= 0 ? instrumentedArraySizes : manualArraySizes).add(size);
          }
        }
      };

  @Before
  public void addSampler() {
    AllocationRecorder.addSampler(sampler);
  }

  @After
  public void removeSampler() {
    AllocationRecorder.removeSampler(sampler);
  }

  @Test
  public void testInstanceSizeIsPerClassAcrossThreads() throws InterruptedException {
    final Object[] sink = new Object[THREADS];
    Thread[] threads = new Thread[THREADS];
    for (int t = 0; t < THREADS; t++) {
      final int index = t;
      threads[t] =
          new Thread(
              new Runnable() {
                @Override
                public void run() {
                  for (int i = 0; i < ALLOCATIONS_PER_THREAD; i++) {
                    // Alternate the classes so that a size cached for one would show up on
                    // the other.
                    sink[index] = (i % 2 == 0) ? new Small() : new Large();
                  }
                }
              });
    }
    for (Thread thread : threads) {
      thread.start();
    }
    for (Thread thread : threads) {
      thread.join();
    }

    int perClass = THREADS * ALLOCATIONS_PER_THREAD / 2;
    assertEquals(perClass, smallSizes.size());
    assertEquals(perClass, largeSizes.size());
    Set<Long> small = new HashSet<Long>(smallSizes);
    Set<Long> large = new HashSet<Long>(largeSizes);
    assertEquals("every Small must have the same size: " + small, 1, small.size());
    assertEquals("every Large must have the same size: " + large, 1, large.size());
    long smallSize = small.iterator().next();
    long largeSize = large.iterator().next();
    assertTrue("Small size must be positive: " + smallSize, smallSize > 0);
    // Large holds eight longs; Small holds one int.
    assertTrue(
        "Large (" + largeSize + ") must be at least 56 bytes bigger than Small (" + smallSize + ")",
        largeSize >= smallSize + 56);
  }

  @Test
  public void testArraySizeFollowsLength() {
    long[] shortArray = new long[1];
    long[] longArray = new long[1000];

    assertEquals(2, instrumentedArraySizes.size());
    long shortSize = instrumentedArraySizes.poll();
    long longSize = instrumentedArraySizes.poll();
    assertTrue("long[1000] must take at least 8000 bytes: " + longSize, longSize >= 8000);
    assertTrue("long[1] must be much smaller than long[1000]: " + shortSize, shortSize < 100);

    // This overload does not tell the recorder that the object is an array.
    AllocationRecorder.recordAllocation(long[].class, shortArray);
    AllocationRecorder.recordAllocation(long[].class, longArray);

    assertEquals(2, manualArraySizes.size());
    assertEquals(shortSize, (long) manualArraySizes.poll());
    assertEquals(longSize, (long) manualArraySizes.poll());
  }
}
