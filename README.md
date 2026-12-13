# Vulkanite for Minecraft 26.3

Vulkanite is a hardware ray tracing extension for Iris. It requests ray tracing features when Minecraft creates its Vulkan device and records acceleration structure builds and ray passes in the game's command buffer. Ray passes use Iris's native textures and storage buffers. Iris continues to manage the raster and compute passes, the shaderpack and its resources.

Vulkanite publishes terrain geometry after Sodium accepts the corresponding chunk build. Section identity and build versions keep stale results from restoring unloaded terrain. An accepted empty mesh also removes the previous geometry. An empty scene builds a zero-instance TLAS.

## Runtime

- Minecraft **26.3** with Java **25** and Fabric Loader **0.20.1**.
- Iris **1.12.1-snapshot** from upstream commit [`8ebd1c2`](https://github.com/IrisShaders/Iris/tree/8ebd1c2ba245cd4a20577f2a6eef83e3fae87a1e) and Sodium **0.9.3-beta.5+mc26.3**.
- Minecraft's Vulkan backend. Use the game argument `--graphicsBackend vulkan`.
- A Vulkan device with `VK_KHR_acceleration_structure`, `VK_KHR_ray_tracing_pipeline` and the shader features listed in [RayTracingFeatures.java](src/main/java/me/cortex/vulkanite/compat/RayTracingFeatures.java). Vulkanite enables its shaderpack extension when the device enabled this feature set.

## Build

Use JDK 25. In the directory containing this repository, build the upstream Iris snapshot.

```sh
git clone --branch 26.3-new https://github.com/IrisShaders/Iris.git iris
git -C iris checkout 8ebd1c2ba245cd4a20577f2a6eef83e3fae87a1e
cd iris
bash ./gradlew :fabric:jar --configure-on-demand
```

From the Vulkanite repository, build the mod and run the unit tests.

```sh
bash ./gradlew build
```

On Windows, use `gradlew.bat` in each repository. The build looks for `../iris/build/libs/iris-fabric-1.12.1-snapshot+mc26.3-local.jar`. Set `-PirisJar=/path/to/iris.jar` to use an Iris jar at another location. The mod jar is `build/libs/vulkanite-0.0.8-vulkan.6.jar`.

## Terrain Light BVH

Opt-in shaderpacks get a two-level BVH for emissive solid and cutout terrain. Vulkanite uses Iris's resolved LabPBR specular sprites to identify candidate faces and estimate sampling weights. Each emitting Sodium section owns its subtree, which is uploaded when the matching BLAS enters the scene. The top tree is rebuilt over emitting sections when they change. Replacing or unloading terrain retires the corresponding light buffers.

The current Dirt RT development build uses Light BVH directly. At the first diffuse surface it resamples candidates using the previous frame's denoised light distribution, traces visibility for the selected candidate, and uses MIS with the continuation ray. [Dirt RT](https://github.com/sjrsjz/Dirt-RT)

The copy task adds a single-candidate Light BVH adapter to compatible older Dirt RT source trees.

```sh
bash ./gradlew prepareDirtRtLightBvh -Pshaderpack="/path/to/Dirt RT"
```

The generated shaderpack is `build/shaderpacks/Dirt RT Light BVH`. Select that pack in Iris with the Vulkanite jar and a LabPBR resource pack that defines emissive terrain textures.

For other ray tracing packs, set `rt.lightBvh = true` in `shaders.properties` and include [light_bvh.glsl](src/main/resources/assets/vulkanite/shaders/include/light_bvh.glsl) in a ray-generation shader with buffer references and 64-bit integers enabled. The library reads set 0 binding 7. `vltSampleTerrainLight` uses world-space positions and three uniform random values. It returns a target position, a geometry descriptor slot, a triangle index and the solid-angle PDF. Use `vltTerrainLightPdf` with the same shading point and a hit's geometry slot and triangle index for MIS.

## Entity LabPBR

The current Dirt RT development build reads the `_n` and `_s` maps that Iris resolves for ray-traced entities. Each missing map falls back to the shader's default material value. The **Entity LabPBR** option in the **Material** menu controls this feature. [Dirt RT](https://github.com/sjrsjz/Dirt-RT)

The copy task adds entity LabPBR to compatible older Dirt RT source trees.

```sh
bash ./gradlew prepareDirtRtEntityPbr -Pshaderpack="/path/to/Dirt RT"
```

Select the generated `build/shaderpacks/Dirt RT Entity PBR` in Iris and use a resource pack with LabPBR maps beside its entity textures. The copy retains the input pack's Light BVH configuration.

Other packs can opt in with `rt.entityPbr = true` in `shaders.properties`. Copy [entity_pbr.glsl](src/main/resources/assets/vulkanite/shaders/include/entity_pbr.glsl) into the pack and include it in a ray-generation shader with `GL_EXT_nonuniform_qualifier` enabled. Set 0 bindings 8–10 provide the sampled images, shared sampler and map indices. Pass the base entity texture slot to `vltEntityPbrMapIndices`. Sample each nonzero result with `vltEntityPbrMap`. The image table is sized to the Vulkan device's descriptor limits. Missing maps and entries that exceed the available slots both return zero.

## Distant Horizons

[Distant Horizons 3.4.1 for 26.3](https://modrinth.com/mod/distanthorizons/version/IhoXrCRh) is optional at runtime. The adapter uses this release's internal mesh and tile layouts, so other versions leave the extension disabled. Gradle resolves the compile-only jar from Modrinth or uses a local copy supplied with `-PdhJar=/path/to/DistantHorizons.jar`. The release jar contains no DH classes.

If Dirt RT already has **Ray Tracing > Distant Horizons** (`RT_DH`), select its directory in Iris and enable DH terrain rendering. To adapt a compatible older copy or package a directory that already includes DH support, run the following task.

```sh
bash ./gradlew zipDirtRtDh -Pshaderpack="/path/to/Dirt RT"
```

Copy `build/shaderpacks/Dirt RT DH.zip` to the shaderpacks directory and select it in Iris. The task preserves the input files and copies an existing integration unchanged. The generated integration enables `RT_DH` by default. Without DH or with this option off, the pack uses ordinary Vulkanite geometry. Iris may report that this pack lacks a DH raster program. The ray passes can use LODs independently of `dh_terrain`.

Vulkanite copies the 24-byte vertices before DH recycles its buffers. The active level's quadtree controls which sections exist, including off-camera sections for secondary rays. Unloaded and empty sections leave the TLAS immediately. Replacements at the same position and adjacent parent/child transitions get priority over ordinary builds. A section changing quality keeps its current BLAS until its replacement is ready. Near terrain takes over a column after the pending Sodium meshes in that column have uploaded.

The renderer budgets a surface for every available section, then prioritizes detail inside the render camera's view. Turning in place, zooming and moving the camera all affect selection. The four side planes use Iris's projection and view rotation so that the vanilla far clip cannot reject distant LODs. If the visible set alone exceeds the budget, sections nearer the camera get priority with a slight preference for existing detail. A visible replacement selected for full detail uploads at that quality in one step.

Detailed meshes just outside the screen edge keep their priority for up to half a second to avoid flickering during small camera movements. A large turn releases that priority immediately. Offscreen sections lose detail in least-recently-visible order and retain their surface for secondary rays. History follows a replacement at the same position and is discarded on unload or a world change.

Dense sections can use a 16 x 16 height field derived from their visible box tops. Each patch retains the occupancy of the original 4 x 4 cells, baked color, light and material. This approximation loses overhangs, caves, fine models and texture detail. Empty or unsupported surfaces never generate synthetic terrain. Ordinary builds target 16 sections or 65,536 quads per frame. Newly loaded regions can take several frames to appear.

The default soft budget estimates 256 bytes per quad and reserves about one sixteenth of the largest device-local heap for LOD geometry. Override it with `-Dvulkanite.dhDetailQuads=2000000`. Coverage can exceed this target when the minimum representations already cost more. Descriptor limits still apply. The `Vulkanite/DH` log reports budget pressure and descriptor exhaustion.

The updated Dirt RT integration uses the Iris DH far plane for projection, primary visibility, path continuations, sun visibility and radiance cache probes. At 256 chunks this gives a limit of about 6,517 blocks. Actual terrain coverage depends on the loaded DH sections. Rays to individual lights stop at the emitter and fog shadows cover the fog volume. With DH inactive, the general ray limit returns to 2,048 blocks. Earlier versions of the pack only extended primary visibility.

DH uses its own material IDs, baked vertex colors and 16 x 16 ratio tiles. The shader decodes those tiles and their alpha independently of the Minecraft block atlas. It uses geometric normals, recognizes water and approximates metal, lava and illuminated blocks. DH does not supply the original LabPBR maps or a reliable per-block emission strength. The terrain Light BVH remains limited to native terrain.

### Shaderpack interface for LODs

* Gate the pack's `rt.distantHorizons = true` property and GLSL code on `VULKANITE_DH` and the same pack option. The macro indicates that the adapter is available. The property enables capture and the two extra storage buffers.
* Include [distant_horizons.glsl](src/main/resources/assets/vulkanite/shaders/include/distant_horizons.glsl) with `GL_EXT_nonuniform_qualifier`. The near-column table and DH tiles use set 0 bindings 11 and 12. Set 1 binding 0 contains both ordinary and LOD geometry buffers.
* Preserve bit `0x400000` in the hit payload. Check this flag before any ordinary vertex fetch. Pass the flagged geometry key, primitive ID and barycentrics to `vltDhLoad`. The result includes RGBA, geometric normal, sky and block light, DH material ID and tile ID.
* The camera uniform at set 0 binding 0 has a float at byte offset 140. It contains the Iris DH far plane in blocks when the bridge is active and zero otherwise.
* LOD instances use mask `0x02`. Include that bit for rays that support LODs. Run any-hit for these instances and reject `vltDhCovered(worldHitPosition, hit.normal)` before applying cutout and transmission rules. Rays that force opaque traversal should use mask `0xfd` to omit LODs.

## Live tests

The bundled probe traces two rays and checks the results through Iris's compute pass and a GPU readback. It expects the old position to become a miss after teleport and chunk unload, and the new position to become a hit.

```sh
bash ./gradlew runSmokeClient -PsmokeTest
bash ./gradlew runSmokeClient -PsmokeTest -Pshaderpack="/path/to/Dirt RT"
bash ./gradlew runSmokeClient -PsmokeTest -PlightBvhSmoke
bash ./gradlew runSmokeClient -PsmokeTest -PlightBvhSmoke -Pshaderpack="/path/to/Dirt RT"
bash ./gradlew runSmokeClient -PsmokeTest -PentityPbrSmoke -Pshaderpack="/path/to/Dirt RT"
bash ./gradlew runSmokeClient -PsmokeTest -PdhSmoke -Pshaderpack="/path/to/Dirt RT"
bash ./gradlew runSmokeClient -PsmokeTest -PdhSmoke=stress -Pshaderpack="/path/to/Dirt RT"
bash ./gradlew runSmokeClient -PsmokeTest -PdhSmoke=off -Pshaderpack="/path/to/Dirt RT"
```

The tests exercise resource reload, window resize and shader toggling in a hidden game window. The standard runs use an isolated world in `build/smoke-client`, copy the supplied pack's `shaders/` directory, and write `smoke-result.txt` in the game directory. To reuse an asset cache, pass `-PassetsDir="/path/to/assets" -PassetIndex=34 -x downloadAssets`. Set `VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation` to enable an installed Vulkan validation layer.

The Light BVH runs use `build/smoke-light-bvh-client` and a generated LabPBR glowstone texture. They check placing and removing emissive terrain and teleporting out of its render distance. The probe compares forward and reverse PDFs on the GPU. The Dirt RT test reads back a marker from successful area-light visibility and emission evaluation.

The DH runs use `build/smoke-dh-client` and the Fabric API shipped in DH. They check the shader option with the mod installed. The enabled run reads GPU markers for a nonempty DH hit, a valid tile and a rejected near-column hit, then checks LOD removal on teleport and recovery after shader reload.

The stress run uses `build/smoke-dh-stress` with normal terrain, 192 chunks of LOD view distance and a 120,000-quad budget. It checks the number of selected and resident sections, GPU hits on reduced terrain, changes in resident detail after a stationary 180-degree turn, and long primary rays after moving the camera away from the generated terrain.

The entity LabPBR run uses `build/smoke-entity-pbr-client` and a resource pack with generated armor stand textures. A GPU readback verifies the textures sampled at ray-traced entity hits, the default material when PBR maps are missing, and the retained normal after the specular map is removed and resources are reloaded.

Live tests were run on Windows with an NVIDIA RTX 4060 Laptop GPU.

With DH 3.4.1 installed, the Vulkan validation layer reported outstanding objects at shutdown (`VUID-vkDestroyDevice-device-05137`). With DH generic rendering disabled, the count was 105 with both `RT_DH=1` and `RT_DH=0`. Without DH the same pack completed shutdown without this error. With generic rendering enabled the count was 182, and while shaders were disabled DH's `BlazeGenericObjectVertexContainer.uploadDataToGpu` issued zero-byte copies (`VUID-VkBufferCopy-size-01988`). These were separate from the GPU hit checks.

The pinned Iris snapshot can reuse a destroyed push-descriptor layout after shaders are disabled and re-enabled. This produces `VUID-VkWriteDescriptorSet-dstSet-00320` in Iris's raster pipeline. The error also reproduced in an Iris and Sodium client without Vulkanite. [Iris shader-library cache](https://github.com/IrisShaders/Iris/blob/8ebd1c2ba245cd4a20577f2a6eef83e3fae87a1e/common/src/main/java/net/irisshaders/iris/vulkan/VulkanShaderCache.java#L132)

## Shaderpack interface

The port retains the four descriptor sets and the geometry encoding used by Vulkanite `rayN` passes. Iris exposes `VULKANITE=1` when ray tracing is available. Dispatch values in `(0, 1]` scale the corresponding screen dimension. Values greater than one use a fixed dispatch size. Passes in the same group must be independent. Vulkanite inserts a shader memory barrier between groups.

## License and credits

Original Vulkanite by mcrcortex and Minecraft 26.2 port by sjrsjz. See [LICENSE.txt](LICENSE.txt).
