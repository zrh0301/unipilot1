package cn.unipilot.core;

import cn.unipilot.core.Model.Window;
import java.util.*;

public final class Intervals {
  private Intervals() {}

  public static List<Window> merge(Collection<Window> source) {
    List<Window> sorted = new ArrayList<>();
    for (Window w : source) sorted.add(w.copy());
    sorted.sort(Comparator.comparingLong(w -> w.start));
    List<Window> r = new ArrayList<>();
    for (Window w : sorted) {
      if (r.isEmpty() || w.start > r.get(r.size() - 1).end) r.add(w);
      else r.get(r.size() - 1).end = Math.max(r.get(r.size() - 1).end, w.end);
    }
    return r;
  }

  public static List<Window> subtract(Collection<Window> source, Collection<Window> blocked) {
    List<Window> r = merge(source);
    for (Window cut : merge(blocked)) {
      List<Window> n = new ArrayList<>();
      for (Window w : r) {
        if (!w.overlaps(cut)) {
          n.add(w);
          continue;
        }
        if (w.start < cut.start) n.add(new Window(w.start, cut.start));
        if (cut.end < w.end) n.add(new Window(cut.end, w.end));
      }
      r = n;
    }
    return r;
  }

  public static List<Window> clip(Collection<Window> source, long now, long deadline) {
    List<Window> r = new ArrayList<>();
    for (Window w : source) {
      long s = Math.max(now, w.start), e = Math.min(deadline, w.end);
      if (s < e) r.add(new Window(s, e));
    }
    return merge(r);
  }

  public static long minutes(Collection<Window> source) {
    return merge(source).stream().mapToLong(Window::minutes).sum();
  }
}
