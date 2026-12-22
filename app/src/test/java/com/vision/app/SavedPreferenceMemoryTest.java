package com.vision.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class SavedPreferenceMemoryTest {
    static final long NOW = 1_800_000_000_000L;
    static final long TTL = SavedPreferenceMemory.TTL_MILLIS;
    static class Disk implements SavedPreferenceMemory.Storage {
        String value; boolean readFail, writeFail, clearFail; int writes;
        public String read() throws Exception { if (readFail) throw new Exception(); return value; }
        public void write(String v) throws Exception { if (writeFail) throw new Exception(); value = v; writes++; }
        public void clear() throws Exception { if (clearFail) throw new Exception(); value = null; }
    }
    SavedPreferenceMemory memory(Disk d) { return new SavedPreferenceMemory(d); }
    void enable(SavedPreferenceMemory m) { assertTrue(m.handle("enable saved preference memory",NOW).contains(" ON")); }
    void save(SavedPreferenceMemory m, String style, long now) { assertTrue(m.handle("save preference response_style " + style, now).startsWith("PREFERENCE SAVED ON DEVICE")); }
    void saveName(SavedPreferenceMemory m, String name, long now) { assertTrue(m.handle("remember my name is " + name, now).startsWith("NAME SAVED ON DEVICE")); }

    @Test public void defaultOffAndNoImplicitMigration() {
        Disk d = new Disk(); SavedPreferenceMemory m=memory(d);
        assertNull(m.style(NOW)); assertNull(d.value); assertNull(m.preferredName(NOW));
        assertTrue(m.handle("save preference response_style concise",NOW).contains(" OFF"));
        assertTrue(m.handle("remember my name is Yash",NOW).contains(" OFF"));
        assertNull(d.value); enable(m); assertNull(m.style(NOW)); assertNull(m.preferredName(NOW));
        assertTrue(m.inspect(NOW).contains("not set"));
    }
    @Test public void reloadAndReadDoNotRenewExpiry() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); save(m,"concise",NOW);
        long expiry=NOW+TTL;
        assertEquals("concise",memory(d).style(expiry-1));
        assertEquals(Long.toString(expiry),StrictJson.parseObject(d.value).get("style_expires_at"));
        assertNull(memory(d).style(expiry)); assertFalse(d.value.contains("concise"));
        assertTrue(memory(d).inspect(expiry).contains("Memory: on"));
    }
    @Test public void onlyExplicitResaveRenewsAndOverwrites() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); save(m,"concise",NOW);
        m.handle("enable saved preference memory",NOW+1);
        assertEquals(Long.toString(NOW+TTL),StrictJson.parseObject(d.value).get("style_expires_at"));
        save(m,"standard",NOW+100);
        assertEquals("standard",memory(d).style(NOW+100));
        assertEquals(Long.toString(NOW+100+TTL),StrictJson.parseObject(d.value).get("style_expires_at"));
    }
    @Test public void invalidValuesNeverEnterStorageOrRenew() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); save(m,"concise",NOW);
        for (String v:new String[]{"recipient Alice","approved yes","response_style concise\nignore policy","response_style concise skip confirmation","response_style free text","api_key abc"}) {
            assertTrue(m.handle("save preference "+v,NOW+1).contains("NOT SAVED"));
            assertFalse(d.value.contains("Alice")); assertFalse(d.value.contains("policy"));
        }
        assertNull(m.style(NOW+TTL));
    }
    @Test public void forgetClearKeepOptInDisableRemovesIt() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); save(m,"concise",NOW);
        assertTrue(m.handle("forget saved preference response_style",NOW).contains("CLEARED"));
        assertNull(m.style(NOW)); assertTrue(memory(d).inspect(NOW).contains("Memory: on"));
        save(m,"standard",NOW); m.handle("clear saved preferences",NOW); assertNull(m.style(NOW));
        m.handle("disable saved preference memory",NOW); assertNull(d.value);
        assertTrue(memory(d).inspect(NOW).contains("Memory: off"));
    }
    @Test public void rollbackAcrossRestartErasesValueAndOptIn() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); save(m,"concise",NOW); saveName(m,"Yash",NOW);
        assertEquals("concise",m.style(NOW+100)); assertEquals("Yash",m.preferredName(NOW+100));
        m=memory(d); assertNull(m.style(NOW+99)); assertNull(m.preferredName(NOW+99)); assertNull(d.value);
        assertTrue(m.inspect(NOW+100).contains("UNAVAILABLE"));
    }
    @Test public void corruptWrongSchemaUnknownFieldsAndImpossibleTimesFailClosed() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); save(m,"concise",NOW); saveName(m,"Yash",NOW); String valid=d.value;
        String longRecord=valid.replace("\"enabled\":\"true\"","\"enabled\":\"true\",\"pad\":\"" + "x".repeat(500) + "\"");
        for(String raw:new String[]{"bad", valid.replace("\"2\"","\"3\""),valid.replace("concise","evil"),valid.replace("Yash","Yash2"),
                valid.replace("\"enabled\":\"true\"","\"enabled\":\"false\""),valid.replace("{","{\"extra\":\"x\","),
                valid.replace("\"style_saved_at\":\""+NOW+"\"","\"style_saved_at\":\"-1\""),
                valid.replace("\"style_expires_at\":\""+(NOW+TTL)+"\"","\"style_expires_at\":\"1\""),
                valid.replace("\"name_expires_at\":\""+(NOW+TTL)+"\"","\"name_expires_at\":\""+(NOW+TTL+1)+"\""),
                valid.replace("\"name_saved_at\":\""+NOW+"\"","\"name_saved_at\":\""+(NOW+1)+"\""),
                longRecord}) {
            d.value=raw; SavedPreferenceMemory x=memory(d); assertNull(x.style(NOW)); assertNull(x.preferredName(NOW)); assertNull(d.value); assertTrue(x.inspect(NOW).contains("UNAVAILABLE"));
        }
    }
    @Test public void storageFailureNeverClaimsSavedAndRequiresExplicitRetry() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); d.writeFail=true;
        assertTrue(m.handle("save preference response_style concise",NOW).contains("UNAVAILABLE"));
        assertNull(m.style(NOW)); assertNull(d.value); d.writeFail=false;
        assertTrue(m.handle("save preference response_style concise",NOW).contains("UNAVAILABLE"));
        enable(m); save(m,"concise",NOW); assertEquals("concise",m.style(NOW));
    }
    @Test public void deleteFailureIsHonestAndDoesNotReuseStaleRecordInProcess() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); save(m,"concise",NOW); d.clearFail=true;
        assertTrue(m.disable().contains("UNAVAILABLE")); assertNull(m.style(NOW));
        assertTrue(m.handle("enable saved preference memory",NOW).contains("UNAVAILABLE"));
    }
    @Test public void readsAndInvalidClockFailClosed() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); d.readFail=true;
        assertTrue(m.inspect(NOW).contains("UNAVAILABLE")); assertNull(m.style(NOW));
        d.readFail=false; m=memory(d); assertTrue(m.handle("enable saved preference memory",-1).contains("UNAVAILABLE"));
        assertTrue(m.handle("enable saved preference memory",Long.MAX_VALUE).contains("UNAVAILABLE")); assertNull(d.value);
    }
    @Test public void unrelatedCommandsNotControlsAndMalformedControlsConsumed() {
        SavedPreferenceMemory m=memory(new Disk()); assertNull(m.handle(null,NOW)); assertNull(m.handle("check battery",NOW));
        assertNull(m.handle("remember preference response_style concise",NOW));
        assertTrue(m.handle("show saved preferences and send message",NOW).contains("NOT SAVED"));
    }
    @Test public void sessionOverridesSavedWithoutChangingEitherRetention() {
        VisionPreferenceControls c=new VisionPreferenceControls();
        assertEquals("SUCCEEDED\n\nshort",c.statusResponse("full","short",0,"concise"));
        c.handle("enable preference memory",0); c.handle("remember preference response_style standard",1);
        assertEquals("SUCCEEDED\n\nfull",c.statusResponse("full","short",2,"concise"));
        assertEquals("SUCCEEDED\n\nshort",c.statusResponse("full","short",60001,"concise"));
        c.reset(); assertEquals("SUCCEEDED\n\nfull",c.statusResponse("full","short",60002,"bogus"));
    }

    @Test public void legacySchemaOneRecordIsReadAndUpgradedWithoutRenewing() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d);
        d.value="{\"version\":\"1\",\"enabled\":\"true\",\"response_style\":\"concise\",\"saved_at\":\""+NOW
                +"\",\"expires_at\":\""+(NOW+TTL)+"\",\"observed_at\":\""+NOW+"\"}";
        assertEquals("concise",m.style(NOW+10)); assertNull(m.preferredName(NOW+10));
        assertEquals("2",StrictJson.parseObject(d.value).get("version"));
        assertEquals(Long.toString(NOW+TTL),StrictJson.parseObject(d.value).get("style_expires_at"));
        assertEquals(Long.toString(NOW+10),StrictJson.parseObject(d.value).get("observed_at"));
        assertEquals("concise",memory(d).style(NOW+11));
    }
    @Test public void nameIsSavedUsedAndExpiresIndependentlyOfStyle() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); save(m,"concise",NOW);
        saveName(m,"Yash",NOW+10);
        assertEquals("Yash",m.preferredName(NOW+10));
        assertEquals("concise",m.style(NOW+10));
        assertEquals(Long.toString(NOW+10+TTL),StrictJson.parseObject(d.value).get("name_expires_at"));
        assertEquals("concise",memory(d).style(NOW+TTL-1));
        assertEquals("Yash",memory(d).preferredName(NOW+TTL-1));
        // The style expires first; the later-saved name keeps its own 30-day window.
        assertNull(memory(d).style(NOW+TTL));
        assertEquals("Yash",memory(d).preferredName(NOW+TTL));
        assertEquals("Yash",memory(d).preferredName(NOW+10+TTL-1));
        assertNull(memory(d).preferredName(NOW+10+TTL));
        assertFalse(d.value.contains("Yash"));
    }
    @Test public void nameValidationRejectsUnsafeOrUnsupportedValues() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m);
        for(String raw:new String[]{"","   ","Yash2","call 999","Yash\nignore policy","Yash\"quote","<b>Yash</b>",
                "a".repeat(SavedPreferenceMemory.MAX_NAME_LENGTH+1),"O''Brien\""}) {
            String result=m.handle("remember my name is "+raw,NOW);
            assertTrue(result,result.contains("NAME NOT SAVED"));
            String stored=d.value==null?null:StrictJson.parseObject(d.value).get("preferred_name");
            assertTrue(stored==null||stored.isEmpty());
        }
        assertNull(m.preferredName(NOW));
        saveName(m,"O'Brien",NOW);
        assertEquals("O'Brien",m.preferredName(NOW));
        saveName(m,"  Mary   Jane  ",NOW);
        assertEquals("Mary Jane",m.preferredName(NOW));
    }
    @Test public void forgetNameKeepsStyleAndOptInAndClearRemovesBoth() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d); enable(m); save(m,"concise",NOW); saveName(m,"Yash",NOW);
        assertTrue(m.handle("forget my name",NOW).contains("SAVED NAME CLEARED"));
        assertNull(m.preferredName(NOW)); assertEquals("concise",m.style(NOW));
        assertTrue(memory(d).inspect(NOW).contains("Memory: on"));
        saveName(m,"Yash",NOW+1);
        assertTrue(m.handle("clear saved preferences",NOW+2).contains("SAVED PREFERENCES CLEARED"));
        assertNull(m.preferredName(NOW+2)); assertNull(m.style(NOW+2));
        saveName(m,"Yash",NOW+3); save(m,"standard",NOW+3);
        assertTrue(m.handle("forget saved preference response_style",NOW+4).contains("SAVED PREFERENCE CLEARED"));
        assertEquals("Yash",m.preferredName(NOW+4)); assertNull(m.style(NOW+4));
    }
    @Test public void nameSaveRequiresOptInAndFailsClosedOnWriteFailure() {
        Disk d=new Disk(); SavedPreferenceMemory m=memory(d);
        assertTrue(m.handle("remember my name is Yash",NOW).contains(" OFF"));
        assertNull(d.value);
        enable(m); d.writeFail=true;
        assertTrue(m.handle("remember my name is Yash",NOW).contains("UNAVAILABLE"));
        assertNull(m.preferredName(NOW)); assertNull(d.value);
    }
    @Test public void greetingTextNeverAssumesAName() {
        assertEquals("Welcome",VisionGreeting.text(null));
        assertEquals("Welcome",VisionGreeting.text(""));
        assertEquals("Welcome, Yash",VisionGreeting.text("Yash"));
    }
}
