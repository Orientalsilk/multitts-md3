package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CleartextUrlPolicyTest {

    @Test
    public void allowsHttpsOrPrivateHttpOnly() {
        assertTrue(CleartextHostPolicy.isUrlAllowed("https://api.openai.com/v1/audio/speech"));
        assertTrue(CleartextHostPolicy.isUrlAllowed("http://127.0.0.1:8080/tts"));
        assertTrue(CleartextHostPolicy.isUrlAllowed(" http://192.168.1.20:10400/x "));
        assertTrue(CleartextHostPolicy.isUrlAllowed("http://[::1]:8080/"));
        assertFalse(CleartextHostPolicy.isUrlAllowed("http://example.com/tts"));
        assertFalse(CleartextHostPolicy.isUrlAllowed("ftp://127.0.0.1/a"));
        assertFalse(CleartextHostPolicy.isUrlAllowed("http://192.168.1.9.evil.com"));
        assertFalse(CleartextHostPolicy.isUrlAllowed("not a url"));
        assertFalse(CleartextHostPolicy.isUrlAllowed(""));
        assertFalse(CleartextHostPolicy.isUrlAllowed(null));
    }

    @Test
    public void githubDownloadWhitelistRequiresHttpsAndGithubHost() {
        assertTrue(CleartextHostPolicy.isGithubHttpsUrl("https://github.com/Orientalsilk/multitts-md3/releases/x.apk"));
        assertTrue(CleartextHostPolicy.isGithubHttpsUrl("https://objects.githubusercontent.com/a.apk"));
        assertTrue(CleartextHostPolicy.isGithubHttpsUrl("https://release-assets.github.com/a.apk"));
        assertFalse(CleartextHostPolicy.isGithubHttpsUrl("http://github.com/a.apk"));
        assertFalse(CleartextHostPolicy.isGithubHttpsUrl("https://evilgithub.com/a.apk"));
        assertFalse(CleartextHostPolicy.isGithubHttpsUrl("https://github.com.evil.com/a.apk"));
        assertFalse(CleartextHostPolicy.isGithubHttpsUrl(null));
    }
}
