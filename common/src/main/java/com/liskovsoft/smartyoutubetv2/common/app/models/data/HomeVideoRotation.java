package com.liskovsoft.smartyoutubetv2.common.app.models.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class HomeVideoRotation {
    private HomeVideoRotation() {
    }

    static List<Integer> order(List<String> current, List<String> previous) {
        List<Integer> result = new ArrayList<>();
        List<Integer> repeated = new ArrayList<>();
        Set<String> seen = previous == null ? new HashSet<>() : new HashSet<>(previous);

        for (int i = 0; i < current.size(); i++) {
            (seen.contains(current.get(i)) ? repeated : result).add(i);
        }

        // If the server returned no new videos, move past the previously leading video.
        if (result.isEmpty() && repeated.size() > 1 && previous != null && !previous.isEmpty()) {
            int lastLead = current.indexOf(previous.get(0));
            if (lastLead >= 0) {
                Collections.rotate(repeated, -(lastLead + 1));
            }
        }

        result.addAll(repeated);
        return result;
    }
}
