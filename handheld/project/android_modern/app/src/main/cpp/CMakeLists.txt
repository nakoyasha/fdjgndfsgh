# Native build for the modernised Android port (replaces jni/Android.mk +
# lib_projects/raknet/jni/Android.mk, which targeted NDK r10e / stlport).
#
# Built by the Android Gradle plugin; see app/build.gradle.kts for the ABIs,
# STL (c++_static) and minSdk.
cmake_minimum_required(VERSION 3.22.1)
project(minecraftpe C CXX)

# The engine is C++98-era code: pin a standard it is known to compile with.
set(CMAKE_CXX_STANDARD 14)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS ON)

# handheld/src (this file lives in handheld/project/android_modern/app/src/main/cpp)
get_filename_component(GAME_SRC "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../../src" ABSOLUTE)

set(LEGACY_FLAGS
    -DANDROID
    -fno-strict-aliasing          # old code type-puns freely
    -Werror=return-type           # a missing return is UB that clang turns
                                  # into crashes on arm64: keep it fatal
    -Wformat -Werror=format-security
    -Wno-deprecated-register -Wno-invalid-source-encoding -Wno-dangling-else -Wno-c++11-narrowing
    # in-class 'static const' members without a definition only link when
    # the compiler folds them; -O0 debug builds don't, so use -O1 there
    $<$<CONFIG:Debug>:-O1>
)

# ---------------------------------------------------------------------------
# NativeActivity glue from the NDK
# ---------------------------------------------------------------------------
add_library(native_app_glue STATIC
    ${ANDROID_NDK}/sources/android/native_app_glue/android_native_app_glue.c)
target_include_directories(native_app_glue PUBLIC
    ${ANDROID_NDK}/sources/android/native_app_glue)

# ---------------------------------------------------------------------------
# RakNet (networking). Single copy: the headers the game includes and the
# sources compiled here both come from handheld/src/raknet.
# ---------------------------------------------------------------------------
file(GLOB RAKNET_SOURCES CONFIGURE_DEPENDS ${GAME_SRC}/raknet/*.cpp)
add_library(raknet STATIC ${RAKNET_SOURCES})
target_compile_options(raknet PRIVATE ${LEGACY_FLAGS})

# ---------------------------------------------------------------------------
# The game
# ---------------------------------------------------------------------------
set(GAME_SOURCES
    ${GAME_SRC}/main_android.cpp
    ${GAME_SRC}/platform/audio/SoundSystemSL.cpp
    ${GAME_SRC}/platform/input/Controller.cpp
    ${GAME_SRC}/platform/input/Keyboard.cpp
    ${GAME_SRC}/platform/input/Mouse.cpp
    ${GAME_SRC}/platform/input/Multitouch.cpp
    ${GAME_SRC}/platform/time.cpp
    ${GAME_SRC}/platform/CThread.cpp
    ${GAME_SRC}/NinecraftApp.cpp
    ${GAME_SRC}/Performance.cpp
    ${GAME_SRC}/SharedConstants.cpp
    ${GAME_SRC}/client/IConfigListener.cpp
    ${GAME_SRC}/client/Minecraft.cpp
    ${GAME_SRC}/client/MouseHandler.cpp
    ${GAME_SRC}/client/Options.cpp
    ${GAME_SRC}/client/OptionsFile.cpp
    ${GAME_SRC}/client/OptionStrings.cpp
    ${GAME_SRC}/client/gamemode/GameMode.cpp
    ${GAME_SRC}/client/gamemode/CreativeMode.cpp
    ${GAME_SRC}/client/gamemode/SurvivalMode.cpp
    ${GAME_SRC}/client/gui/components/Button.cpp
    ${GAME_SRC}/client/gui/components/GuiElement.cpp
    ${GAME_SRC}/client/gui/components/GuiElementContainer.cpp
    ${GAME_SRC}/client/gui/components/ImageButton.cpp
    ${GAME_SRC}/client/gui/components/ItemPane.cpp
    ${GAME_SRC}/client/gui/components/InventoryPane.cpp
    ${GAME_SRC}/client/gui/components/LargeImageButton.cpp
    ${GAME_SRC}/client/gui/components/NinePatch.cpp
    ${GAME_SRC}/client/gui/components/OptionsGroup.cpp
    ${GAME_SRC}/client/gui/components/OptionsItem.cpp
    ${GAME_SRC}/client/gui/components/OptionsPane.cpp
    ${GAME_SRC}/client/gui/components/RolledSelectionListH.cpp
    ${GAME_SRC}/client/gui/components/RolledSelectionListV.cpp
    ${GAME_SRC}/client/gui/components/ScrolledSelectionList.cpp
    ${GAME_SRC}/client/gui/components/ScrollingPane.cpp
    ${GAME_SRC}/client/gui/components/Slider.cpp
    ${GAME_SRC}/client/gui/components/SmallButton.cpp
    ${GAME_SRC}/client/gui/Font.cpp
    ${GAME_SRC}/client/gui/Gui.cpp
    ${GAME_SRC}/client/gui/GuiComponent.cpp
    ${GAME_SRC}/client/gui/Screen.cpp
    ${GAME_SRC}/client/gui/screens/ScreenChooser.cpp
    ${GAME_SRC}/client/gui/screens/ArmorScreen.cpp
    ${GAME_SRC}/client/gui/screens/ChatScreen.cpp
    ${GAME_SRC}/client/gui/screens/ConfirmScreen.cpp
    ${GAME_SRC}/client/gui/screens/ChestScreen.cpp
    ${GAME_SRC}/client/gui/screens/DeathScreen.cpp
    ${GAME_SRC}/client/gui/screens/FurnaceScreen.cpp
    ${GAME_SRC}/client/gui/screens/InBedScreen.cpp
    ${GAME_SRC}/client/gui/screens/IngameBlockSelectionScreen.cpp
    ${GAME_SRC}/client/gui/screens/JoinGameScreen.cpp
    ${GAME_SRC}/client/gui/screens/OptionsScreen.cpp
    ${GAME_SRC}/client/gui/screens/PauseScreen.cpp
    ${GAME_SRC}/client/gui/screens/ProgressScreen.cpp
    ${GAME_SRC}/client/gui/screens/RenameMPLevelScreen.cpp
    ${GAME_SRC}/client/gui/screens/SelectWorldScreen.cpp
    ${GAME_SRC}/client/gui/screens/StartMenuScreen.cpp
    ${GAME_SRC}/client/gui/screens/TextEditScreen.cpp
    ${GAME_SRC}/client/gui/screens/touch/TouchIngameBlockSelectionScreen.cpp
    ${GAME_SRC}/client/gui/screens/touch/TouchJoinGameScreen.cpp
    ${GAME_SRC}/client/gui/screens/touch/TouchSelectWorldScreen.cpp
    ${GAME_SRC}/client/gui/screens/touch/TouchStartMenuScreen.cpp
    ${GAME_SRC}/client/gui/screens/UploadPhotoScreen.cpp
    ${GAME_SRC}/client/gui/screens/crafting/CraftingFilters.cpp
    ${GAME_SRC}/client/gui/screens/crafting/PaneCraftingScreen.cpp
    ${GAME_SRC}/client/gui/screens/crafting/StonecutterScreen.cpp
    ${GAME_SRC}/client/gui/screens/crafting/WorkbenchScreen.cpp
    ${GAME_SRC}/client/model/ChickenModel.cpp
    ${GAME_SRC}/client/model/CowModel.cpp
    ${GAME_SRC}/client/model/HumanoidModel.cpp
    ${GAME_SRC}/client/model/PigModel.cpp
    ${GAME_SRC}/client/model/SheepFurModel.cpp
    ${GAME_SRC}/client/model/SheepModel.cpp
    ${GAME_SRC}/client/model/QuadrupedModel.cpp
    ${GAME_SRC}/client/model/geom/Cube.cpp
    ${GAME_SRC}/client/model/geom/ModelPart.cpp
    ${GAME_SRC}/client/model/geom/Polygon.cpp
    ${GAME_SRC}/client/particle/Particle.cpp
    ${GAME_SRC}/client/particle/ParticleEngine.cpp
    ${GAME_SRC}/client/player/LocalPlayer.cpp
    ${GAME_SRC}/client/player/RemotePlayer.cpp
    ${GAME_SRC}/client/player/input/KeyboardInput.cpp
    ${GAME_SRC}/client/player/input/touchscreen/TouchscreenInput.cpp
    ${GAME_SRC}/client/renderer/Chunk.cpp
    ${GAME_SRC}/client/renderer/EntityTileRenderer.cpp
    ${GAME_SRC}/client/renderer/GameRenderer.cpp
    ${GAME_SRC}/client/renderer/ItemInHandRenderer.cpp
    ${GAME_SRC}/client/renderer/LevelRenderer.cpp
    ${GAME_SRC}/client/renderer/RenderChunk.cpp
    ${GAME_SRC}/client/renderer/RenderList.cpp
    ${GAME_SRC}/client/renderer/Tesselator.cpp
    ${GAME_SRC}/client/renderer/Textures.cpp
    ${GAME_SRC}/client/renderer/TileRenderer.cpp
    ${GAME_SRC}/client/renderer/gles.cpp
    ${GAME_SRC}/client/renderer/culling/Frustum.cpp
    ${GAME_SRC}/client/renderer/entity/ArrowRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/ChickenRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/EntityRenderDispatcher.cpp
    ${GAME_SRC}/client/renderer/entity/EntityRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/FallingTileRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/HumanoidMobRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/ItemRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/ItemSpriteRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/MobRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/PaintingRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/PlayerRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/SheepRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/TntRenderer.cpp
    ${GAME_SRC}/client/renderer/entity/TripodCameraRenderer.cpp
    ${GAME_SRC}/client/renderer/ptexture/DynamicTexture.cpp
    ${GAME_SRC}/client/renderer/tileentity/ChestRenderer.cpp
    ${GAME_SRC}/client/renderer/tileentity/SignRenderer.cpp
    ${GAME_SRC}/client/renderer/tileentity/TileEntityRenderDispatcher.cpp
    ${GAME_SRC}/client/renderer/tileentity/TileEntityRenderer.cpp
    ${GAME_SRC}/client/sound/Sound.cpp
    ${GAME_SRC}/client/sound/SoundEngine.cpp
    ${GAME_SRC}/locale/I18n.cpp
    ${GAME_SRC}/nbt/Tag.cpp
    ${GAME_SRC}/network/command/CommandServer.cpp
    ${GAME_SRC}/network/ClientSideNetworkHandler.cpp
    ${GAME_SRC}/network/NetEventCallback.cpp
    ${GAME_SRC}/network/Packet.cpp
    ${GAME_SRC}/network/RakNetInstance.cpp
    ${GAME_SRC}/network/ServerSideNetworkHandler.cpp
    ${GAME_SRC}/server/ServerLevel.cpp
    ${GAME_SRC}/server/ServerPlayer.cpp
    ${GAME_SRC}/util/DataIO.cpp
    ${GAME_SRC}/util/Mth.cpp
    ${GAME_SRC}/util/StringUtils.cpp
    ${GAME_SRC}/util/PerfTimer.cpp
    ${GAME_SRC}/util/PerfRenderer.cpp
    ${GAME_SRC}/world/Direction.cpp
    ${GAME_SRC}/world/entity/AgableMob.cpp
    ${GAME_SRC}/world/entity/Entity.cpp
    ${GAME_SRC}/world/entity/EntityFactory.cpp
    ${GAME_SRC}/world/entity/FlyingMob.cpp
    ${GAME_SRC}/world/entity/HangingEntity.cpp
    ${GAME_SRC}/world/entity/Mob.cpp
    ${GAME_SRC}/world/entity/MobCategory.cpp
    ${GAME_SRC}/world/entity/Motive.cpp
    ${GAME_SRC}/world/entity/Painting.cpp
    ${GAME_SRC}/world/entity/PathfinderMob.cpp
    ${GAME_SRC}/world/entity/SynchedEntityData.cpp
    ${GAME_SRC}/world/entity/ai/control/MoveControl.cpp
    ${GAME_SRC}/world/entity/animal/Animal.cpp
    ${GAME_SRC}/world/entity/animal/Chicken.cpp
    ${GAME_SRC}/world/entity/animal/Cow.cpp
    ${GAME_SRC}/world/entity/animal/Pig.cpp
    ${GAME_SRC}/world/entity/animal/Sheep.cpp
    ${GAME_SRC}/world/entity/animal/WaterAnimal.cpp
    ${GAME_SRC}/world/entity/item/FallingTile.cpp
    ${GAME_SRC}/world/entity/item/ItemEntity.cpp
    ${GAME_SRC}/world/entity/item/PrimedTnt.cpp
    ${GAME_SRC}/world/entity/item/TripodCamera.cpp
    ${GAME_SRC}/world/entity/monster/Creeper.cpp
    ${GAME_SRC}/world/entity/monster/Monster.cpp
    ${GAME_SRC}/world/entity/monster/PigZombie.cpp
    ${GAME_SRC}/world/entity/monster/Skeleton.cpp
    ${GAME_SRC}/world/entity/monster/Spider.cpp
    ${GAME_SRC}/world/entity/monster/Zombie.cpp
    ${GAME_SRC}/world/entity/projectile/Arrow.cpp
    ${GAME_SRC}/world/entity/projectile/Throwable.cpp
    ${GAME_SRC}/world/entity/player/Inventory.cpp
    ${GAME_SRC}/world/entity/player/Player.cpp
    ${GAME_SRC}/world/food/SimpleFoodData.cpp
    ${GAME_SRC}/world/inventory/BaseContainerMenu.cpp
    ${GAME_SRC}/world/inventory/ContainerMenu.cpp
    ${GAME_SRC}/world/inventory/FillingContainer.cpp
    ${GAME_SRC}/world/inventory/FurnaceMenu.cpp
    ${GAME_SRC}/world/item/ArmorItem.cpp
    ${GAME_SRC}/world/item/BedItem.cpp
    ${GAME_SRC}/world/item/DyePowderItem.cpp
    ${GAME_SRC}/world/item/Item.cpp
    ${GAME_SRC}/world/item/ItemInstance.cpp
    ${GAME_SRC}/world/item/HangingEntityItem.cpp
    ${GAME_SRC}/world/item/HatchetItem.cpp
    ${GAME_SRC}/world/item/HoeItem.cpp
    ${GAME_SRC}/world/item/PickaxeItem.cpp
    ${GAME_SRC}/world/item/ShovelItem.cpp
    ${GAME_SRC}/world/item/crafting/ArmorRecipes.cpp
    ${GAME_SRC}/world/item/crafting/Recipe.cpp
    ${GAME_SRC}/world/item/crafting/Recipes.cpp
    ${GAME_SRC}/world/item/crafting/FurnaceRecipes.cpp
    ${GAME_SRC}/world/item/crafting/OreRecipes.cpp
    ${GAME_SRC}/world/item/crafting/StructureRecipes.cpp
    ${GAME_SRC}/world/item/crafting/ToolRecipes.cpp
    ${GAME_SRC}/world/item/crafting/WeaponRecipes.cpp
    ${GAME_SRC}/world/level/Explosion.cpp
    ${GAME_SRC}/world/level/Level.cpp
    ${GAME_SRC}/world/level/LightLayer.cpp
    ${GAME_SRC}/world/level/LightUpdate.cpp
    ${GAME_SRC}/world/level/MobSpawner.cpp
    ${GAME_SRC}/world/level/Region.cpp
    ${GAME_SRC}/world/level/TickNextTickData.cpp
    ${GAME_SRC}/world/level/biome/Biome.cpp
    ${GAME_SRC}/world/level/biome/BiomeSource.cpp
    ${GAME_SRC}/world/level/chunk/LevelChunk.cpp
    ${GAME_SRC}/world/level/dimension/Dimension.cpp
    ${GAME_SRC}/world/level/levelgen/CanyonFeature.cpp
    ${GAME_SRC}/world/level/levelgen/DungeonFeature.cpp
    ${GAME_SRC}/world/level/levelgen/LargeCaveFeature.cpp
    ${GAME_SRC}/world/level/levelgen/LargeFeature.cpp
    ${GAME_SRC}/world/level/levelgen/RandomLevelSource.cpp
    ${GAME_SRC}/world/level/levelgen/feature/Feature.cpp
    ${GAME_SRC}/world/level/levelgen/synth/ImprovedNoise.cpp
    ${GAME_SRC}/world/level/levelgen/synth/PerlinNoise.cpp
    ${GAME_SRC}/world/level/levelgen/synth/Synth.cpp
    ${GAME_SRC}/world/level/material/Material.cpp
    ${GAME_SRC}/world/level/pathfinder/Path.cpp
    ${GAME_SRC}/world/level/storage/ExternalFileLevelStorage.cpp
    ${GAME_SRC}/world/level/storage/ExternalFileLevelStorageSource.cpp
    ${GAME_SRC}/world/level/storage/FolderMethods.cpp
    ${GAME_SRC}/world/level/storage/LevelData.cpp
    ${GAME_SRC}/world/level/storage/LevelStorageSource.cpp
    ${GAME_SRC}/world/level/storage/RegionFile.cpp
    ${GAME_SRC}/world/level/tile/BedTile.cpp
    ${GAME_SRC}/world/level/tile/ChestTile.cpp
    ${GAME_SRC}/world/level/tile/CropTile.cpp
    ${GAME_SRC}/world/level/tile/DoorTile.cpp
    ${GAME_SRC}/world/level/tile/EntityTile.cpp
    ${GAME_SRC}/world/level/tile/FurnaceTile.cpp
    ${GAME_SRC}/world/level/tile/GrassTile.cpp
    ${GAME_SRC}/world/level/tile/HeavyTile.cpp
    ${GAME_SRC}/world/level/tile/LightGemTile.cpp
    ${GAME_SRC}/world/level/tile/MelonTile.cpp
    ${GAME_SRC}/world/level/tile/Mushroom.cpp
    ${GAME_SRC}/world/level/tile/NetherReactor.cpp
    ${GAME_SRC}/world/level/tile/NetherReactorPattern.cpp
    ${GAME_SRC}/world/level/tile/StairTile.cpp
    ${GAME_SRC}/world/level/tile/StemTile.cpp
    ${GAME_SRC}/world/level/tile/StoneSlabTile.cpp
    ${GAME_SRC}/world/level/tile/TallGrass.cpp
    ${GAME_SRC}/world/level/tile/Tile.cpp
    ${GAME_SRC}/world/level/tile/TrapDoorTile.cpp
    ${GAME_SRC}/world/level/tile/entity/ChestTileEntity.cpp
    ${GAME_SRC}/world/level/tile/entity/NetherReactorTileEntity.cpp
    ${GAME_SRC}/world/level/tile/entity/SignTileEntity.cpp
    ${GAME_SRC}/world/level/tile/entity/TileEntity.cpp
    ${GAME_SRC}/world/level/tile/entity/FurnaceTileEntity.cpp
    ${GAME_SRC}/world/phys/HitResult.cpp
)

add_library(minecraftpe SHARED ${GAME_SOURCES})
target_include_directories(minecraftpe PRIVATE ${GAME_SRC})
target_compile_options(minecraftpe PRIVATE ${LEGACY_FLAGS})

target_link_libraries(minecraftpe
    native_app_glue
    raknet
    android
    log
    EGL
    GLESv1_CM
    OpenSLES
)

target_link_options(minecraftpe PRIVATE
    # Keep ANativeActivity_onCreate (from the glue) exported even though
    # nothing in our code references it.
    -u ANativeActivity_onCreate
    # 16 KB page-size compatibility (required by Google Play for Android 15+
    # devices; NDK r28+ does this by default, explicit for older NDKs).
    -Wl,-z,max-page-size=16384
    -Wl,--gc-sections
)
