package com.sp3.foundry.platform.document;

import java.util.ArrayList;
import java.util.List;

/** Keeps the current heading path ("Chapter > Section") while a document is read top to bottom. */
final class HeadingTrail {

    private final List<String> titles = new ArrayList<>();

    void enter(int level, String title) {
        int depth = Math.max(1, Math.min(level, 6));
        while (titles.size() >= depth) {
            titles.remove(titles.size() - 1);
        }
        while (titles.size() < depth - 1) {
            titles.add("");
        }
        titles.add(title.strip());
    }

    /** The path, or null before the first heading. Empty levels that were skipped are left out. */
    String path() {
        String joined = String.join(" > ", titles.stream().filter(t -> !t.isEmpty()).toList());
        return joined.isEmpty() ? null : (joined.length() > 500 ? joined.substring(0, 500) : joined);
    }
}
