package com.liskovsoft.smartyoutubetv2.common.app.models.data;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class HomeVideoRotationTest {
    @Test
    public void preservesServerOrderOnFirstLoad() {
        assertEquals(Arrays.asList(0, 1, 2), HomeVideoRotation.order(Arrays.asList("a", "b", "c"), null));
    }

    @Test
    public void prioritizesNewVideosWithoutDroppingAny() {
        List<String> previous = Arrays.asList("a", "b", "c");
        List<String> current = Arrays.asList("a", "x", "c", "y");
        assertEquals(Arrays.asList(1, 3, 0, 2), HomeVideoRotation.order(current, previous));
    }

    @Test
    public void cyclesThroughUnchangedRecommendations() {
        List<String> current = Arrays.asList("a", "b", "c");
        assertEquals(Arrays.asList(1, 2, 0), HomeVideoRotation.order(current, current));
        assertEquals(Arrays.asList(2, 0, 1), HomeVideoRotation.order(current, Arrays.asList("b", "c", "a")));
        assertEquals(Arrays.asList(0, 1, 2), HomeVideoRotation.order(current, Arrays.asList("c", "a", "b")));
    }

    @Test
    public void leavesEmptyAndSingleVideoRowsUnchanged() {
        List<String> previous = Arrays.asList("a", "b", "c");
        assertEquals(Collections.emptyList(), HomeVideoRotation.order(Collections.emptyList(), previous));
        assertEquals(Collections.singletonList(0), HomeVideoRotation.order(Collections.singletonList("a"), previous));
    }
}
