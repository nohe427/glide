package com.bumptech.glide.load.engine.prefill;

import java.util.Map;
import java.util.NoSuchElementException;

final class PreFillQueue {

  private final PreFillType[] keys;
  private final int[] counts;
  private int activeTypes;
  private long bitmapsRemaining;
  private int keyIndex;

  public PreFillQueue(Map<PreFillType, Integer> bitmapsPerType) {
    int capacity = bitmapsPerType.size();
    this.keys = new PreFillType[capacity];
    this.counts = new int[capacity];

    int index = 0;
    long total = 0;
    for (Map.Entry<PreFillType, Integer> entry : bitmapsPerType.entrySet()) {
      PreFillType key = entry.getKey();
      Integer count = entry.getValue();
      if (key != null && count != null && count > 0) {
        keys[index] = key;
        counts[index] = count;
        index++;
        total += count;
      }
    }
    this.activeTypes = index;
    this.bitmapsRemaining = total;
  }

  public PreFillType remove() {
    if (activeTypes == 0) {
      throw new NoSuchElementException("PreFillQueue is empty");
    }
    PreFillType result = keys[keyIndex];

    int remainingForResult = counts[keyIndex] - 1;
    if (remainingForResult <= 0) {
      int tailCount = activeTypes - keyIndex - 1;
      if (tailCount > 0) {
        System.arraycopy(keys, keyIndex + 1, keys, keyIndex, tailCount);
        System.arraycopy(counts, keyIndex + 1, counts, keyIndex, tailCount);
      }
      activeTypes--;
      keys[activeTypes] = null;
      counts[activeTypes] = 0;
    } else {
      counts[keyIndex] = remainingForResult;
    }
    bitmapsRemaining--;

    // Avoid divide by 0.
    keyIndex = activeTypes == 0 ? 0 : (keyIndex + 1) % activeTypes;

    return result;
  }

  public int getSize() {
    return (int) Math.min(bitmapsRemaining, Integer.MAX_VALUE);
  }

  public boolean isEmpty() {
    return bitmapsRemaining <= 0;
  }
}
