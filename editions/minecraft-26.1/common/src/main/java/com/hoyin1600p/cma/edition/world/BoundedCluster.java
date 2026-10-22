package com.hoyin1600p.cma.edition.world;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/** Breadth-first traversal expands only matching, in-bounds nodes and retains at most six neighbors per block. */
public final class BoundedCluster {
    private BoundedCluster() {
    }

    public static <T> List<T> collect(T start, int maximum, Predicate<T> inBounds,
                                      Predicate<T> matches, Function<T, List<T>> neighbors) {
        if (maximum < 1) {
            throw new IllegalArgumentException("maximum must be positive");
        }
        ArrayDeque<T> queue = new ArrayDeque<>();
        Set<T> visited = new HashSet<>();
        List<T> result = new ArrayList<>();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty() && result.size() < maximum) {
            T current = queue.removeFirst();
            // Check bounds (including loadedness) before inspecting a node's state.
            if (!inBounds.test(current) || !matches.test(current)) {
                continue;
            }
            result.add(current);
            if (result.size() == maximum) {
                break;
            }
            for (T next : neighbors.apply(current)) {
                if (inBounds.test(next) && visited.add(next)) {
                    queue.addLast(next);
                }
            }
        }
        return List.copyOf(result);
    }
}
