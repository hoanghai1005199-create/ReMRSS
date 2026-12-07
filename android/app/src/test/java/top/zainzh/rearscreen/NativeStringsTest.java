package top.zainzh.rearscreen;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

public class NativeStringsTest {
    @Test
    public void compatibilityAppNameResolvesThroughItsStringResource() {
        String value = NativeStrings.get(null, "app_name_compatibility", resourceId ->
                resourceId == R.string.app_name_compatibility ? "Yingqiao Lab" : "unexpected resource");

        assertEquals("Yingqiao Lab", value);
        assertNotEquals("app_name_compatibility", value);
    }
}
