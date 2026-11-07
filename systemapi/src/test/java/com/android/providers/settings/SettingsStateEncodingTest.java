package com.android.providers.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.util.TypedXmlSerializer;

import com.android.internal.util.FastXmlSerializer;
import com.android.internal.util.XmlUtils;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** 验收：AS-03.5。 */
public class SettingsStateEncodingTest {

    @Test
    public void undefinedVersionIsWrittenWithNewEncoding() {
        assertEquals(SettingsStateApi26.SETTINGS_VERSION_NEW_ENCODING,
                SettingsStateApi26.versionForWrite(SettingsStateApi26.VERSION_UNDEFINED));
        assertEquals(SettingsStateApi31.SETTINGS_VERSION_NEW_ENCODING,
                SettingsStateApi31.versionForWrite(SettingsStateApi31.VERSION_UNDEFINED));
        assertEquals(SettingsStateApi31.SETTINGS_VERSION_NEW_ENCODING,
                SettingsStateApi31.versionForWrite(120));
    }

    @Test
    public void knownVersionIsKept() {
        assertEquals(169, SettingsStateApi26.versionForWrite(169));
        assertEquals(169, SettingsStateApi31.versionForWrite(169));
    }

    @Test
    public void api26NullTagIsNotWrittenAsLiteralNull() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FastXmlSerializer serializer = new FastXmlSerializer();
        serializer.setOutput(out, StandardCharsets.UTF_8.name());
        serializer.startDocument(null, true);
        SettingsStateApi26.writeSingleSetting(
                SettingsStateApi26.versionForWrite(SettingsStateApi26.VERSION_UNDEFINED),
                serializer, "1", "10123", "abc", "abc", "pkg", null, false);
        serializer.endDocument();

        String xml = out.toString(StandardCharsets.UTF_8.name());
        assertTrue(xml, xml.contains("value=\"abc\""));
        assertFalse(xml, xml.contains("tag="));
    }

    @Test
    public void api31NullTagIsNotWrittenAsLiteralNull() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TypedXmlSerializer serializer = XmlUtils.makeTyped(new FastXmlSerializer());
        serializer.setOutput(out, StandardCharsets.UTF_8.name());
        serializer.startDocument(null, true);
        SettingsStateApi31.writeSingleSetting(
                SettingsStateApi31.versionForWrite(SettingsStateApi31.VERSION_UNDEFINED),
                serializer, "1", "10123", "abc", "abc", "pkg", null, false, false);
        serializer.endDocument();

        String xml = out.toString(StandardCharsets.UTF_8.name());
        assertTrue(xml, xml.contains("value=\"abc\""));
        assertFalse(xml, xml.contains("tag="));
    }
}
