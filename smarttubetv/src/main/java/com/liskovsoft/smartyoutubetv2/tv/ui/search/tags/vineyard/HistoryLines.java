package com.liskovsoft.smartyoutubetv2.tv.ui.search.tags.vineyard;

// Coordinates are measured from the reading edge. RTL mirrors the final bounds.
final class HistoryLines {
    final int[] line;
    final int[] start;
    final int[] width;
    final int count;
    final int visible;

    HistoryLines(int[] measured, int available, int gap, int limit) {
        width = new int[measured.length];
        line = new int[measured.length];
        start = new int[measured.length];
        int row = 0;
        int next = 0;
        for (int i = 0; i < measured.length; i++) {
            width[i] = Math.min(available, measured[i]);
            if (next > 0 && next + width[i] > available) {
                row++;
                next = 0;
            }
            line[i] = row;
            start[i] = next;
            next += width[i] + gap;
        }
        count = measured.length == 0 ? 0 : row + 1;
        visible = Math.min(count, limit);
    }

    int left(int index, int available, boolean rtl) {
        return rtl ? available - start[index] - width[index] : start[index];
    }

    int horizontal(int from, boolean right, boolean rtl) {
        int target = from + (right == rtl ? -1 : 1);
        return target >= 0 && target < line.length ? target : from;
    }

    int vertical(int from, int direction) {
        int targetLine = line[from] + direction;
        int best = -1;
        int distance = Integer.MAX_VALUE;
        for (int i = 0; i < line.length; i++) {
            if (line[i] != targetLine) {
                continue;
            }
            // Double the center coordinate to preserve half-pixel differences.
            int delta = Math.abs(2 * (start[i] - start[from]) + width[i] - width[from]);
            if (delta < distance) {
                distance = delta;
                best = i;
            }
        }
        return best;
    }

    int firstVisible(int first, int index) {
        first = Math.max(0, Math.min(first, count - visible));
        if (index < 0 || index >= line.length) {
            return first;
        }
        return Math.max(line[index] - visible + 1, Math.min(first, line[index]));
    }
}
