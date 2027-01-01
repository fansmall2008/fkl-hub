package com.fkl.hub.agent.launch;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArgsTemplateTest {

    @Test
    void tokenizeHandlesQuotesAndWhitespace() {
        assertEquals(List.of("-L", "C:\\Retro Arch\\cores\\x.dll", "--appendconfig", "a b.cfg"),
                ArgsTemplate.tokenize("-L \"C:\\Retro Arch\\cores\\x.dll\" --appendconfig 'a b.cfg'"));
        assertEquals(List.of("-L", "abc"), ArgsTemplate.tokenize("-L  \t \"abc"));
        assertEquals(List.of("a", "", "b"), ArgsTemplate.tokenize("a \"\" b"));
        assertTrue(ArgsTemplate.tokenize(null).isEmpty());
        assertTrue(ArgsTemplate.tokenize("   ").isEmpty());
    }

    @Test
    void expandDefaultTemplateTogglesFullscreen() {
        assertEquals(List.of("-L", "/c/core.so", "/r/game.cue", "--fullscreen"),
                ArgsTemplate.expand(LaunchProfile.DEFAULT_ARGS_TEMPLATE, "/c/core.so", "/r/game.cue", true));
        assertEquals(List.of("-L", "/c/core.so", "/r/game.cue"),
                ArgsTemplate.expand(LaunchProfile.DEFAULT_ARGS_TEMPLATE, "/c/core.so", "/r/game.cue", false));
    }

    @Test
    void expandKeepsPathsWithSpacesAsSingleToken() {
        List<String> args = ArgsTemplate.expand("-L \"{core}\" \"{rom}\" {fullscreen}",
                "C:\\Retro Arch\\cores\\pcsx.dll", "C:\\hub\\cache\\My Game (USA).cue", false);
        assertEquals(List.of("-L", "C:\\Retro Arch\\cores\\pcsx.dll", "C:\\hub\\cache\\My Game (USA).cue"), args);
    }

    @Test
    void expandSupportsEmbeddedPlaceholders() {
        assertEquals(List.of("--rom=/r/My Game.cue", "-L/c/core.so"),
                ArgsTemplate.expand("--rom={rom} -L{core}", "/c/core.so", "/r/My Game.cue", false));
    }

    @Test
    void expandCustomTemplateWithoutPlaceholders() {
        assertEquals(List.of("-L", "/c/core.so", "/r/game.cue", "--video-driver", "gl", "--fullscreen"),
                ArgsTemplate.expand("-L {core} {rom} --video-driver gl {fullscreen}",
                        "/c/core.so", "/r/game.cue", true));
        assertTrue(ArgsTemplate.expand("", "/c/core.so", "/r/game.cue", true).isEmpty());
    }
}
