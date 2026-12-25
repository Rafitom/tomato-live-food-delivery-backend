package com.tomato.live;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TomatoLiveApplicationTests {
    @Test void distanceCalculationReturnsZeroForSamePoint() {
        assertEquals(0.0, DispatchService.distanceKm(17.4,78.4,17.4,78.4),0.0001);
    }
}
