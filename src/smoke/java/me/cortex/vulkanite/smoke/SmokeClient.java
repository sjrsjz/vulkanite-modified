package me.cortex.vulkanite.smoke;

import me.cortex.vulkanite.client.Vulkanite;
import me.cortex.vulkanite.compat.RaytracingPackState;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.irisshaders.iris.Iris;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Automated test world in an isolated Gradle run directory. */
public final class SmokeClient implements ClientModInitializer {
    private final boolean probe = Boolean.getBoolean("vulkanite.smokeProbe");
    private final boolean lightBvh = Boolean.getBoolean("vulkanite.lightBvhSmoke");
    private final boolean entityPbr = Boolean.getBoolean("vulkanite.entityPbrSmoke");
    private final boolean dh = Boolean.getBoolean("vulkanite.dhSmoke");
    private final boolean dhStress = Boolean.getBoolean("vulkanite.dhStress");
    private final boolean dhOff = Boolean.getBoolean("vulkanite.dhOff");
    private boolean worldRequested;
    private int nextDhReadback;
    private boolean movedForDh;
    private boolean checkingFarHit;
    private Set<Long> westDetail;
    private int ticks;
    private int phase;
    private int lightStep;
    private boolean entityFixturesPlaced;
    private int nextEntityReadback;
    private java.util.concurrent.CompletableFuture<Void> reload;
    private ProbeReadback readback;

    @Override public void onInitializeClient() {
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> ClientTickEvents.END_CLIENT_TICK.register(this::tick));
    }

    private void tick(Minecraft client) {
        if (!worldRequested) {
            // With DH present Iris delays shaderpack discovery until its first keybind tick.
            if (dh && ++ticks < 30) return;
            ticks = 0;
            worldRequested = true;
            var settings = new LevelSettings("Vulkanite regression", GameType.CREATIVE,
                    LevelSettings.DifficultySettings.DEFAULT, true, WorldDataConfiguration.DEFAULT);
            client.createWorldOpenFlows().createFreshLevel("smoke-" + System.currentTimeMillis(), settings,
                    new WorldOptions(12345, false, false),
                    dhStress ? WorldPresets::createNormalWorldDimensions : WorldPresets::createTestWorldDimensions, null);
            return;
        }
        if (phase == 6) {
            // DH cleans up its queued render-thread releases after leaving the world.
            if (++ticks >= 80) client.stop();
            return;
        }
        if (client.level == null || client.player == null) return;
        if (++ticks < 120) return;
        try {
            var manager = Vulkanite.INSTANCE.getAccelerationManager();
            int lights = manager.getTerrainLightCount();
            if (phase != 4 && !RaytracingPackState.isActive()) throw new AssertionError("Native RT pipeline is inactive");
            switch (phase) {
                case 0 -> {
                    // The far-distance check looks back at the previously generated LODs. New
                    // vanilla chunks at the camera can still be waiting for world generation.
                    if (!checkingFarHit && manager.getTerrainSectionCount() == 0) {
                        if (dhStress && ticks < 600) return;
                        throw new AssertionError("No live terrain BLAS");
                    }
                    if (dhOff && (manager.getLodCount() != 0 || me.cortex.vulkanite.compat.dh.DhCompat.capture != null)) {
                        throw new AssertionError("RT_DH=0 did not disable LOD capture");
                    }
                    if (dh && !dhOff && !checkDh(client, manager.getLodCount())) return;
                    if (entityPbr) {
                        if (!entityFixturesPlaced) {
                            placeEntityFixtures(client, 0);
                            entityFixturesPlaced = true;
                            ticks = 0;
                            return;
                        }
                        if (!checkEntityPbr(true)) return;
                    }
                    if (lightBvh) {
                        if (lightStep == 0) {
                            setLights(client, 0, true);
                            lightStep = 1;
                            ticks = 0;
                            return;
                        }
                        requireLights(lights, lightStep != 2);
                        if (!checkRays(55, 1234, lights)) return;
                        if (lightStep == 1 || lightStep == 2) {
                            log("PASS: " + (lightStep == 1 ? "emitter publication" : "emitter removal after block edit"));
                            setLights(client, 0, lightStep == 2);
                            lightStep++;
                            ticks = 0;
                            return;
                        }
                    } else if (!checkRays(55, 1234, 0)) return;
                    log("Live world loaded, " + manager.getTerrainSectionCount() + " terrain sections");
                    command(client, dhStress ? "tp @p 9216 110 0" : "tp @p 4096 100 0");
                }
                case 1 -> {
                    if (manager.getTerrainSections().stream().anyMatch(pos -> Math.abs(pos.x()) < 32)) {
                        throw new AssertionError("Unloaded terrain reappeared near the old player position");
                    }
                    if (dh && !dhOff && manager.getLodOrigins().stream().anyMatch(pos -> Math.abs(pos.x()) < 64)) {
                        throw new AssertionError("Old DH terrain survived teleport beyond its view distance");
                    }
                    if (lightBvh) requireLights(lights, lightStep == 4);
                    if (!checkRays(1234, 55, lights)) return;
                    if (lightBvh && lightStep == 3) {
                        log("PASS: old terrain lights removed after teleport/unload");
                        setLights(client, 4096, true);
                        lightStep = 4;
                        ticks = 0;
                        return;
                    }
                    log("PASS: old terrain removed after teleport/unload");
                    if (entityPbr) {
                        placeEntityFixtures(client, 4096);
                        Files.delete(Path.of("resourcepacks/Vulkanite-entity-pbr/assets/minecraft/textures/entity/armorstand/armorstand_s.png"));
                    }
                    reload = client.reloadResourcePacks();
                }
                case 2 -> {
                    if (!reload.isDone()) return;
                    reload.join();
                    if (lightBvh) requireLights(lights, true);
                    if (entityPbr && !checkEntityPbr(false)) return;
                    log("PASS: resource-pack reload");
                    if (!org.lwjgl.sdl.SDLVideo.SDL_SetWindowSize(client.getWindow().handle(), 800, 450)) {
                        throw new AssertionError("Could not resize the test window");
                    }
                }
                case 3 -> {
                    var target = client.gameRenderer.mainRenderTarget();
                    if (target.width != 800 || target.height != 450) {
                        throw new AssertionError("Main render target did not resize: " + target.width + "x" + target.height);
                    }
                    log("PASS: window/SSBO resize");
                    Iris.toggleShaders(client, false);
                }
                case 4 -> {
                    if (RaytracingPackState.isActive()) throw new AssertionError("Ray tracing remained active with shaders disabled");
                    if (manager.getTerrainSectionCount() != 0) throw new AssertionError("Terrain retained after disabling shaders");
                    if (lightBvh) requireLights(lights, false);
                    if (manager.getLodCount() != 0) throw new AssertionError("LOD retained after disabling shaders");
                    log("PASS: shader disable");
                    Iris.toggleShaders(client, true);
                }
                case 5 -> {
                    if (manager.getTerrainSectionCount() == 0) throw new AssertionError("No terrain after re-enabling shaders");
                    if (lightBvh) requireLights(lights, true);
                    if (!checkRays(1234, 55, lights)) return;
                    if (entityPbr && !checkEntityPbr(false)) return;
                    if (dh && !dhOff && manager.getLodCount() == 0) {
                        if (ticks < 600) return;
                        throw new AssertionError("DH did not recover after shader re-enable");
                    }
                    log("PASS: shader re-enable");
                    String pack = probe ? "native ray hit/miss through Iris compute" : "live Dirt RT";
                    Files.writeString(Path.of("smoke-result.txt"), "PASS: " + pack
                            + (dhOff ? ", RT_DH=0" : dh ? ", DH GPU tile hit and near exclusion" : "")
                            + (lightBvh ? ", Light BVH" : "") + (entityPbr ? ", entity LabPBR" : "")
                            + ", unload, reload, resize, disable/re-enable\n");
                    if (dh) client.disconnectWithSavingScreen();
                    else client.stop();
                }
            }
            phase++; ticks = 0;
        } catch (Exception | AssertionError e) {
            if (readback != null) readback.close();
            log("FAIL: " + e);
            try { Files.writeString(Path.of("smoke-result.txt"), "FAIL: " + e); }
            catch (java.io.IOException ignored) {}
            client.stop();
            throw new IllegalStateException("Vulkanite smoke test failed", e);
        }
    }

    private static void requireLights(int count, boolean expected) {
        if ((count > 0) != expected) throw new AssertionError("Terrain light count " + count + ", expected " + (expected ? "positive" : "zero"));
    }

    private static void command(Minecraft client, String text) {
        var server = client.getSingleplayerServer();
        server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), text));
    }

    private static void setLights(Minecraft client, int x, boolean present) {
        String block = present ? "glowstone" : "air";
        command(client, "fill " + (x + 1) + " 7 1 " + (x + 4) + " 7 4 " + block);
        command(client, "setblock " + (x - 4) + " 7 1 " + block);
        if (present) command(client, "tp @p " + (x + 9.5) + " 4 2.5 90 30");
    }

    private static void placeEntityFixtures(Minecraft client, int x) {
        command(client, "setblock " + (x + 4) + " 99 0 stone");
        command(client, "summon armor_stand " + (x + 0.5) + " 100 0.5 {ShowArms:1b,NoGravity:1b}");
        command(client, "summon cow " + (x + 1.0) + " 100 2.0 {NoAI:1b,NoGravity:1b,Silent:1b}");
        command(client, "tp @p " + (x + 4.5) + " 100 0.5 90 6");
    }

    private boolean checkDh(Minecraft client, int count) {
        if (!movedForDh) {
            if (dhStress) command(client, "gamemode spectator @p");
            command(client, dhStress ? "tp @p 144 180 0 90 30" : "tp @p 144 25 0 90 10");
            movedForDh = true;
            ticks = 0;
            return false;
        }
        if (ticks > 1500) throw new AssertionError("Timed out waiting for DH, live LODs " + count);
        var stats = Vulkanite.INSTANCE.getAccelerationManager().getLodStats();
        if (ticks % 100 == 0) log("Waiting for DH, live LODs " + count + ", " + stats);
        if (dhStress && !checkingFarHit && readback == null && (stats.originalQuads() <= 120000 || stats.surfaces() == 0
                || stats.selected() != count || stats.pending() != 0)) return false;
        if (westDetail != null) {
            // The camera turned 180 degrees without crossing a chunk boundary. Check actual
            // TLAS attribute sizes, not just the requested quality in the next upload plan.
            if (stats.pinnedDetail().isEmpty() || westDetail.containsAll(stats.pinnedDetail())) return false;
            log("PASS: stationary turn moved detail from west " + westDetail + " to east " + stats.pinnedDetail()
                    + " with " + count + " live and " + stats.pinned() + " protected sections");
            westDetail = null;
            command(client, "gamemode creative @p");
            command(client, "tp @p 2688 260 0 90 4");
            checkingFarHit = true;
            ticks = nextDhReadback = 0;
            return false;
        }
        if (readback == null) {
            if (count == 0 || ticks < nextDhReadback) return false;
            readback = new ProbeReadback(Integer.getInteger("vulkanite.dhProbeBinding"));
            return false;
        }
        Integer markers = readback.markers();
        if (markers == null) return false;
        readback.close();
        readback = null;
        int expected = checkingFarHit ? 16 : dhStress ? 15 : 7;
        if ((markers & expected) != expected) {
            log("DH GPU markers " + markers);
            nextDhReadback = ticks + 60;
            return false;
        }
        if (checkingFarHit) {
            log("PASS: DH primary ray hit beyond 2,048 blocks");
            return true;
        }
        if (dhStress && (stats.selected() != count || stats.surfaces() == 0 || stats.pending() != 0
                || stats.pinnedDetail().isEmpty())) return false;
        log("PASS: DH GPU material and tile hit and near-column rejection, live LODs " + count + ", " + stats);
        if (dhStress) {
            log("PASS: reduced surface hit with all DH sections resident");
            westDetail = stats.pinnedDetail();
            command(client, "tp @p 144 180 0 -90 30");
            ticks = nextDhReadback = 0;
            return false;
        }
        return true;
    }

    private boolean checkEntityPbr(boolean expectSpecular) {
        if (readback == null) {
            if (ticks < nextEntityReadback) return false;
            readback = new ProbeReadback(Integer.getInteger("vulkanite.entityPbrProbeBinding"));
            return false;
        }
        Integer markers = readback.markers();
        if (markers == null) return false;
        readback.close();
        readback = null;
        int expected = expectSpecular ? 3 : 6;
        if ((markers & expected) != expected) {
            if (ticks > 360) {
                throw new AssertionError("Dirt RT entity PBR markers " + markers + ", expected " + expected);
            }
            nextEntityReadback = ticks + 20;
            return false;
        }
        nextEntityReadback = 0;
        log(expectSpecular ? "PASS: entity hits sampled LabPBR normal/specular and default materials"
                : "PASS: entity hits sampled the retained normal and the missing-specular default");
        return true;
    }

    private boolean checkRays(int oldRay, int newRay, int expectedLights) {
        if (!probe && (!lightBvh || expectedLights == 0)) return true;
        if (readback == null) {
            readback = new ProbeReadback(probe ? 1 : Integer.getInteger("vulkanite.dirtLightProbeBinding", 7));
            return false;
        }
        if (probe ? !readback.verify(oldRay, newRay, expectedLights) : !readback.verifyDirtLighting()) return false;
        readback.close();
        readback = null;
        if (probe) {
            log("PASS: Iris compute readback of ray results " + oldRay + "/" + newRay);
            if (lightBvh) log("PASS: Light BVH GPU forward/reverse PDF and " + expectedLights + " terrain emitters");
        } else {
            log("PASS: Dirt RT evaluated a visible terrain area light from " + expectedLights + " emitters");
        }
        return true;
    }

    private static void log(String message) {
        LoggerFactory.getLogger("Vulkanite/Smoke").info(message);
    }
}
