package com.samadhanpoint.triage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TriageEngineTest {
    @Test
    void detectsEnglishHindiAndMarathiLanguages() {
        assertEquals("en", TriageEngine.detectLanguage("There is a deep pothole near the school gate"));
        assertEquals("hi", TriageEngine.detectLanguage("हमारे इलाके में पिछले कई दिनों से पानी नहीं आ रहा है"));
        assertEquals("mr", TriageEngine.detectLanguage("आमच्या परिसरातील मुख्य रस्त्यावरील पथदिवे बंद आहेत"));
        assertEquals("hi", TriageEngine.detectLanguage("mujhe pichhle 4 din se paani nahi mil raha hai"));
        assertEquals("mr", TriageEngine.detectLanguage("aamchya bhagat rasta kharab aahe krupaya madat kara"));
    }

    @Test
    void enforcesRoutingPrecedenceForStreetlightsAndWater() {
        assertEquals("ELECTRICITY_STREETLIGHTS",
                TriageEngine.detectCategory("main road street light is not working at night"));
        assertEquals("WATER_SUPPLY",
                TriageEngine.detectCategory("water pipeline leakage flooding the main road"));
        assertEquals("ROADS_POTHOLES",
                TriageEngine.detectCategory("deep pothole on the damaged road near station"));
        assertEquals("WASTE_MANAGEMENT",
                TriageEngine.detectCategory("garbage not collected from dustbin for 4 days"));
        assertEquals("URBAN_SANITATION",
                TriageEngine.detectCategory("open manhole and blocked sewer drainage"));
    }

    @Test
    void detectsUrgencyAndSimilarity() {
        assertEquals("CRITICAL", TriageEngine.detectUrgency("open manhole emergency near school"));
        assertEquals("HIGH", TriageEngine.detectUrgency("urgent deep pothole causing trouble"));
        assertEquals("LOW", TriageEngine.detectUrgency("minor inquiry about park painting"));
        assertEquals("MEDIUM", TriageEngine.detectUrgency("water supply timing request"));

        double same = TriageEngine.similarity("deep pothole near school gate", "deep pothole near school gate");
        double diff = TriageEngine.similarity("deep pothole near school gate", "street light off in market");
        double stopwordOnlyOverlap = TriageEngine.similarity("there is a problem in the area", "there is a problem in the city");
        assertEquals(1.0, same, 0.0001);
        assertTrue(diff < 0.3);
        assertTrue(stopwordOnlyOverlap < 0.7);
    }
}
