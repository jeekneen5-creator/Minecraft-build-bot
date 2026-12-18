package com.sleek.human;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.FrontAndTop;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractCauldronBlock;
import net.minecraft.world.level.block.AmethystClusterBlock;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.BaseCoralWallFanBlock;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BaseTorchBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.BigDripleafBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.CakeBlock;
import net.minecraft.world.level.block.CalibratedSculkSensorBlock;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.CartographyTableBlock;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.ComposterBlock;
import net.minecraft.world.level.block.CrafterBlock;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.DaylightDetectorBlock;
import net.minecraft.world.level.block.DecoratedPotBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DragonEggBlock;
import net.minecraft.world.level.block.DropperBlock;
import net.minecraft.world.level.block.EnchantingTableBlock;
import net.minecraft.world.level.block.EndRodBlock;
import net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerBedBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.GrindstoneBlock;
import net.minecraft.world.level.block.GrowingPlantBlock;
import net.minecraft.world.level.block.HangingRootsBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.LightningRodBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.LoomBlock;
import net.minecraft.world.level.block.MossyCarpetBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SmithingTableBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SporeBlossomBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.StonecutterBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.TripWireHookBlock;
import net.minecraft.world.level.block.TurtleEggBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.WallSkullBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BellAttachType;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec3;

public final class RedstonePlacementRules {
    private RedstonePlacementRules() {}

    public static boolean isWaterSource(BlockState state) {
        return state.is(Blocks.WATER)
                && state.hasProperty(LiquidBlock.LEVEL)
                && state.getValue(LiquidBlock.LEVEL) == 0;
    }

    public static boolean isFlowingWater(BlockState state) {
        return state.is(Blocks.WATER)
                && (!state.hasProperty(LiquidBlock.LEVEL) || state.getValue(LiquidBlock.LEVEL) != 0);
    }

    public static boolean isLavaSource(BlockState state) {
        return state.is(Blocks.LAVA)
                && state.hasProperty(LiquidBlock.LEVEL)
                && state.getValue(LiquidBlock.LEVEL) == 0;
    }

    public static boolean isFlowingLava(BlockState state) {
        return state.is(Blocks.LAVA)
                && (!state.hasProperty(LiquidBlock.LEVEL) || state.getValue(LiquidBlock.LEVEL) != 0);
    }

    public static boolean isWaterloggedExpected(BlockState state) {
        if (state.hasProperty(SlabBlock.TYPE) && state.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
            return false;
        }
        return state.hasProperty(BlockStateProperties.WATERLOGGED)
                && state.getValue(BlockStateProperties.WATERLOGGED)
                && state.getBlock() instanceof LiquidBlockContainer;
    }

    public static boolean needsWaterBucket(BlockState expected) {
        return isWaterSource(expected) || isWaterloggedExpected(expected);
    }

    /**
     * True when clicking supportState with a WATER_BUCKET (sneaking if required by {@link #needsSneakToPourFluid})
     * will pour water into the adjacent air/waterloggable block rather than getting trapped inside supportState.
     */
    public static boolean canSupportWaterPour(BlockState supportState) {
        return !supportState.canBeReplaced();
    }

    public static boolean canSupportLavaPour(BlockState supportState) {
        return !supportState.canBeReplaced();
    }

    public static boolean canSupportFluidPour(BlockState supportState, boolean isLava) {
        return isLava ? canSupportLavaPour(supportState) : canSupportWaterPour(supportState);
    }

    /**
     * In MC 26.3 BucketItem.emptyContents: sneaking prevents waterlogging a dry LiquidBlockContainer and
     * forces the bucket to pour into the adjacent block instead.
     */
    public static boolean needsSneakToPourFluid(BlockState supportState, boolean isLava) {
        if (isInteractiveBlock(supportState)) return true;
        if (!isLava && supportState.getBlock() instanceof LiquidBlockContainer) {
            return !(supportState.hasProperty(BlockStateProperties.WATERLOGGED)
                    && supportState.getValue(BlockStateProperties.WATERLOGGED));
        }
        return false;
    }

    public static boolean isReplaceableObstacle(ClientLevel level, BlockPos pos, BlockState actual) {
        return actual.canBeReplaced()
                && !actual.isAir()
                && actual.getFluidState().isEmpty()
                && !actual.getShape(level, pos).isEmpty();
    }

    public static Item getRequiredItem(BlockState expected) {
        if (isWaterSource(expected)) return Items.WATER_BUCKET;
        if (isLavaSource(expected)) return Items.LAVA_BUCKET;
        if (expected.is(Blocks.TRIPWIRE)) return Items.STRING;
        return expected.getBlock().asItem();
    }

    public static int getRequiredItemCount(BlockState expected) {
        if (expected.hasProperty(SlabBlock.TYPE) && expected.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
            return 2;
        }
        if (expected.hasProperty(CandleBlock.CANDLES)) {
            return expected.getValue(CandleBlock.CANDLES);
        }
        if (expected.hasProperty(SeaPickleBlock.PICKLES)) {
            return expected.getValue(SeaPickleBlock.PICKLES);
        }
        if (expected.hasProperty(TurtleEggBlock.EGGS)) {
            return expected.getValue(TurtleEggBlock.EGGS);
        }
        if (expected.getBlock() instanceof net.minecraft.world.level.block.SegmentableBlock seg
                && expected.hasProperty(seg.getSegmentAmountProperty())) {
            return expected.getValue(seg.getSegmentAmountProperty());
        }
        if (expected.hasProperty(FlowerBedBlock.AMOUNT)) {
            return expected.getValue(FlowerBedBlock.AMOUNT);
        }
        if (expected.hasProperty(SnowLayerBlock.LAYERS)) {
            return expected.getValue(SnowLayerBlock.LAYERS);
        }
        if (expected.getBlock() instanceof MultifaceBlock) {
            return Math.max(1, MultifaceBlock.availableFaces(expected).size());
        }
        return 1;
    }

    public static int getRemainingItemCount(BlockState actual, BlockState expected) {
        int total = getRequiredItemCount(expected);
        if (actual.getBlock() != expected.getBlock()) {
            return total;
        }
        if (expected.hasProperty(SlabBlock.TYPE)
                && expected.getValue(SlabBlock.TYPE) == SlabType.DOUBLE
                && actual.hasProperty(SlabBlock.TYPE)
                && actual.getValue(SlabBlock.TYPE) != SlabType.DOUBLE) {
            return 1;
        }
        if (expected.hasProperty(CandleBlock.CANDLES) && actual.hasProperty(CandleBlock.CANDLES)) {
            return Math.max(0, expected.getValue(CandleBlock.CANDLES) - actual.getValue(CandleBlock.CANDLES));
        }
        if (expected.hasProperty(SeaPickleBlock.PICKLES) && actual.hasProperty(SeaPickleBlock.PICKLES)) {
            return Math.max(0, expected.getValue(SeaPickleBlock.PICKLES) - actual.getValue(SeaPickleBlock.PICKLES));
        }
        if (expected.hasProperty(TurtleEggBlock.EGGS) && actual.hasProperty(TurtleEggBlock.EGGS)) {
            return Math.max(0, expected.getValue(TurtleEggBlock.EGGS) - actual.getValue(TurtleEggBlock.EGGS));
        }
        if (expected.getBlock() instanceof net.minecraft.world.level.block.SegmentableBlock seg
                && expected.hasProperty(seg.getSegmentAmountProperty())
                && actual.hasProperty(seg.getSegmentAmountProperty())) {
            return Math.max(0, expected.getValue(seg.getSegmentAmountProperty()) - actual.getValue(seg.getSegmentAmountProperty()));
        }
        if (expected.hasProperty(FlowerBedBlock.AMOUNT) && actual.hasProperty(FlowerBedBlock.AMOUNT)) {
            return Math.max(0, expected.getValue(FlowerBedBlock.AMOUNT) - actual.getValue(FlowerBedBlock.AMOUNT));
        }
        if (expected.hasProperty(SnowLayerBlock.LAYERS) && actual.hasProperty(SnowLayerBlock.LAYERS)) {
            return Math.max(0, expected.getValue(SnowLayerBlock.LAYERS) - actual.getValue(SnowLayerBlock.LAYERS));
        }
        if (expected.getBlock() instanceof MultifaceBlock) {
            return Math.max(0, MultifaceBlock.availableFaces(expected).size()
                    - MultifaceBlock.availableFaces(actual).size());
        }
        return 0;
    }

    public static boolean shouldSkipSecondaryPart(BlockState expected) {
        if (expected.isAir()
                || isFlowingWater(expected)
                || isFlowingLava(expected)
                || expected.is(Blocks.BUBBLE_COLUMN)
                || expected.is(Blocks.PISTON_HEAD)
                || expected.is(Blocks.MOVING_PISTON)
                || expected.is(Blocks.FIRE)
                || expected.is(Blocks.SOUL_FIRE)) {
            return true;
        }
        if (getRequiredItem(expected) == Items.AIR) {
            return true;
        }
        if (expected.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && expected.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
            return true;
        }
        return expected.hasProperty(BlockStateProperties.BED_PART)
                && expected.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD;
    }

    /**
     * Checks whether the dry block itself (type, orientation, half, slab type, right-click config) matches expected,
     * ignoring WATERLOGGED so dry blocks waiting for waterlogging are NOT treated as wrong blocks.
     */
    public static boolean isDryBlockCorrect(BlockState actual, BlockState expected) {
        if (isWaterSource(expected)) {
            return actual.is(Blocks.WATER) && actual.getFluidState().isSource();
        }
        if (isLavaSource(expected)) {
            return actual.is(Blocks.LAVA) && actual.getFluidState().isSource();
        }
        if (expected.is(Blocks.DIRT) && actual.is(Blocks.GRASS_BLOCK)) {
            return true;
        }
        if (actual.getBlock() != expected.getBlock()) return false;

        if (mismatch(actual, expected, BlockStateProperties.FACING)) return false;
        if (mismatch(actual, expected, BlockStateProperties.FACING_HOPPER)) return false;
        if (mismatch(actual, expected, BlockStateProperties.ATTACH_FACE)) return false;
        if (mismatch(actual, expected, BlockStateProperties.BELL_ATTACHMENT)) return false;
        if (mismatch(actual, expected, PointedDripstoneBlock.TIP_DIRECTION)) return false;

        boolean ignoreHorizFacing = (expected.getBlock() instanceof LeverBlock || expected.getBlock() instanceof ButtonBlock)
                && expected.hasProperty(BlockStateProperties.ATTACH_FACE)
                && expected.getValue(BlockStateProperties.ATTACH_FACE) != AttachFace.WALL;

        if (!ignoreHorizFacing && mismatch(actual, expected, BlockStateProperties.HORIZONTAL_FACING)) return false;
        if (mismatch(actual, expected, BlockStateProperties.AXIS)) return false;
        if (mismatch(actual, expected, BlockStateProperties.ORIENTATION)) return false;
        if (mismatch(actual, expected, BlockStateProperties.HALF)) return false;
        if (mismatch(actual, expected, BlockStateProperties.HANGING)) return false;
        if (mismatch(actual, expected, SlabBlock.TYPE)) return false;
        if (mismatch(actual, expected, CandleBlock.CANDLES)) return false;
        if (mismatch(actual, expected, SeaPickleBlock.PICKLES)) return false;
        if (mismatch(actual, expected, TurtleEggBlock.EGGS)) return false;
        if (expected.getBlock() instanceof net.minecraft.world.level.block.SegmentableBlock seg
                && mismatch(actual, expected, seg.getSegmentAmountProperty())) {
            return false;
        }
        if (mismatch(actual, expected, FlowerBedBlock.AMOUNT)) return false;
        if (mismatch(actual, expected, SnowLayerBlock.LAYERS)) return false;
        if (mismatch(actual, expected, BlockStateProperties.ROTATION_16)) return false;
        if (expected.getBlock() instanceof DoorBlock && mismatch(actual, expected, BlockStateProperties.DOOR_HINGE)) {
            return false;
        }
        if (expected.getBlock() instanceof CeilingHangingSignBlock && mismatch(actual, expected, BlockStateProperties.ATTACHED)) {
            return false;
        }
        if (expected.getBlock() instanceof MultifaceBlock
                && !MultifaceBlock.availableFaces(actual).equals(MultifaceBlock.availableFaces(expected))) {
            return false;
        }
        if (mismatch(actual, expected, BlockStateProperties.RAIL_SHAPE_STRAIGHT)) return false;
        if (expected.hasProperty(BlockStateProperties.RAIL_SHAPE) && actual.hasProperty(BlockStateProperties.RAIL_SHAPE)) {
            RailShape expShape = expected.getValue(BlockStateProperties.RAIL_SHAPE);
            RailShape actShape = actual.getValue(BlockStateProperties.RAIL_SHAPE);
            boolean expFlat = (expShape == RailShape.NORTH_SOUTH || expShape == RailShape.EAST_WEST);
            boolean actFlat = (actShape == RailShape.NORTH_SOUTH || actShape == RailShape.EAST_WEST);
            if (expFlat && actFlat && expShape != actShape) {
                return false;
            }
        }

        if (expected.hasProperty(BlockStateProperties.CHEST_TYPE) && actual.hasProperty(BlockStateProperties.CHEST_TYPE)) {
            ChestType wantChest = expected.getValue(BlockStateProperties.CHEST_TYPE);
            ChestType actChest = actual.getValue(BlockStateProperties.CHEST_TYPE);
            if (wantChest == ChestType.SINGLE && actChest != ChestType.SINGLE) {
                return false;
            }
            if (wantChest != ChestType.SINGLE && actChest != ChestType.SINGLE && actChest != wantChest) {
                return false;
            }
        }

        return !needsRightClickConfig(actual, expected);
    }

    public static boolean isBlockCorrect(BlockState actual, BlockState expected) {
        if (!isDryBlockCorrect(actual, expected)) return false;
        if (isWaterloggedExpected(expected)) {
            return actual.hasProperty(BlockStateProperties.WATERLOGGED)
                    && actual.getValue(BlockStateProperties.WATERLOGGED);
        }
        return true;
    }

    /**
     * True when the dry block is already placed & properly configured/merged, and ONLY still needs
     * a Water Bucket right-click to waterlog it.
     */
    public static boolean needsWaterlogging(ClientLevel level, BlockPos pos, BlockState actual, BlockState expected) {
        if (!isWaterloggedExpected(expected)) return false;
        if (actual.hasProperty(BlockStateProperties.WATERLOGGED) && actual.getValue(BlockStateProperties.WATERLOGGED)) {
            return false;
        }
        if (!isDryBlockCorrect(actual, expected)) return false;
        // For double chests, ensure partner merge is valid before waterlogging
        if (expected.getBlock() instanceof ChestBlock
                && expected.hasProperty(BlockStateProperties.CHEST_TYPE)
                && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            ChestType wantType = expected.getValue(BlockStateProperties.CHEST_TYPE);
            if (wantType != ChestType.SINGLE) {
                BlockPos partnerPos = pos.relative(ChestBlock.getConnectedDirection(expected));
                BlockState partner = level.getBlockState(partnerPos);
                if (partner.getBlock() == expected.getBlock()
                        && partner.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                        && partner.getValue(BlockStateProperties.HORIZONTAL_FACING) == expected.getValue(BlockStateProperties.HORIZONTAL_FACING)) {
                    return actual.getValue(BlockStateProperties.CHEST_TYPE) == wantType;
                }
            }
        }
        return true;
    }

    /**
     * World-aware block validation: also verifies that a double-chest half actually merged
     * with its partner once both halves are present in the world (preventing two single chests on hoppers).
     */
    public static boolean isBlockCorrect(ClientLevel level, BlockPos pos, BlockState actual, BlockState expected) {
        if (!isBlockCorrect(actual, expected)) return false;
        if (expected.getBlock() instanceof ChestBlock
                && expected.hasProperty(BlockStateProperties.CHEST_TYPE)
                && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            ChestType wantType = expected.getValue(BlockStateProperties.CHEST_TYPE);
            if (wantType != ChestType.SINGLE) {
                BlockPos partnerPos = pos.relative(ChestBlock.getConnectedDirection(expected));
                BlockState partner = level.getBlockState(partnerPos);
                if (partner.getBlock() == expected.getBlock()
                        && partner.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                        && partner.getValue(BlockStateProperties.HORIZONTAL_FACING) == expected.getValue(BlockStateProperties.HORIZONTAL_FACING)) {
                    return actual.getValue(BlockStateProperties.CHEST_TYPE) == wantType;
                }
            }
        }
        return true;
    }

    public static boolean canBlockSurviveAt(ClientLevel level, BlockPos targetPos, BlockState expected) {
        if (isWaterSource(expected) || isLavaSource(expected)) return true;

        // Gravity blocks (Sand, Gravel, Concrete Powder, Anvils, Dragon Egg):
        // Vanilla canSurvive() returns true over open air, which would dump stacks to the floor!
        if (expected.getBlock() instanceof FallingBlock) {
            BlockPos belowPos = targetPos.below();
            BlockState below = level.getBlockState(belowPos);
            if (FallingBlock.isFree(below)) return false;
            if (below.is(Blocks.SCAFFOLDING) && !com.sleek.blueprint.BlueprintManager.isBlueprintScaffolding(belowPos)) {
                return false;
            }
        }

        // Never place water-washable redstone/torches/carpets into standing/flowing water or lava
        if (isWaterWashable(expected)) {
            var fluid = level.getFluidState(targetPos);
            if (!fluid.isEmpty() && (!expected.hasProperty(BlockStateProperties.WATERLOGGED)
                    || fluid.is(net.minecraft.tags.FluidTags.LAVA))) {
                return false;
            }
        }

        // 2-block tall doors/plants require replaceable upper cell; 2-block beds require replaceable head cell
        if (expected.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && expected.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER
                && !level.getBlockState(targetPos.above()).canBeReplaced()) {
            return false;
        }
        if (expected.hasProperty(BlockStateProperties.BED_PART)
                && expected.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT
                && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                && !level.getBlockState(targetPos.relative(expected.getValue(BlockStateProperties.HORIZONTAL_FACING))).canBeReplaced()) {
            return false;
        }

        return expected.canSurvive(level, targetPos);
    }

    /**
     * True when placing this chest against (supportPos, clickedFace) with the given sneak flag
     * will produce the desired SINGLE vs DOUBLE (LEFT/RIGHT) chest type in vanilla MC 26.3.
     */
    public static boolean isValidChestPlacement(ClientLevel level, BlockPos targetPos, BlockState expected,
                                                BlockPos supportPos, Direction clickedFace, boolean sneak) {
        if (!(expected.getBlock() instanceof ChestBlock)
                || !expected.hasProperty(BlockStateProperties.CHEST_TYPE)
                || !expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return true;
        }
        ChestType wantType = expected.getValue(BlockStateProperties.CHEST_TYPE);
        Direction wantFacing = expected.getValue(BlockStateProperties.HORIZONTAL_FACING);
        BlockState supportState = level.getBlockState(supportPos);

        if (wantType == ChestType.SINGLE) {
            if (sneak && clickedFace.getAxis().isHorizontal() && supportState.getBlock() == expected.getBlock()
                    && supportState.hasProperty(BlockStateProperties.CHEST_TYPE)
                    && supportState.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE
                    && supportState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                    && supportState.getValue(BlockStateProperties.HORIZONTAL_FACING).getAxis() != clickedFace.getAxis()) {
                return false;
            }
            if (!sneak) {
                for (Direction side : new Direction[]{wantFacing.getClockWise(), wantFacing.getCounterClockWise()}) {
                    BlockState nb = level.getBlockState(targetPos.relative(side));
                    if (nb.getBlock() == expected.getBlock()
                            && nb.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                            && nb.getValue(BlockStateProperties.HORIZONTAL_FACING) == wantFacing
                            && nb.hasProperty(BlockStateProperties.CHEST_TYPE)
                            && nb.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE) {
                        return false;
                    }
                }
            }
            return true;
        }

        // Double chest (LEFT or RIGHT)
        Direction partnerDir = ChestBlock.getConnectedDirection(expected);
        BlockPos partnerPos = targetPos.relative(partnerDir);
        BlockState partnerState = level.getBlockState(partnerPos);
        boolean partnerReady = partnerState.getBlock() == expected.getBlock()
                && partnerState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                && partnerState.getValue(BlockStateProperties.HORIZONTAL_FACING) == wantFacing
                && partnerState.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE;

        if (partnerReady) {
            if (sneak) {
                // Sneaking ONLY merges if clicking the horizontal side face of the partner chest itself!
                return supportPos.equals(partnerPos) && clickedFace.getAxis().isHorizontal();
            }
            // In MC 26.3 ChestBlock.getChestType, candidatePartnerFacing tries facing.getClockWise() before
            // getCounterClockWise()! If wrongSide is the clockwise side and has an unmerged SINGLE chest,
            // normal placement would merge with the wrong neighbor unless we sneak-click partnerPos instead.
            Direction wrongDir = partnerDir.getOpposite();
            if (wrongDir == wantFacing.getClockWise()) {
                BlockState wrongSide = level.getBlockState(targetPos.relative(wrongDir));
                if (wrongSide.getBlock() == expected.getBlock()
                        && wrongSide.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                        && wrongSide.getValue(BlockStateProperties.HORIZONTAL_FACING) == wantFacing
                        && wrongSide.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE) {
                    return false;
                }
            }
            return true;
        }
        // Partner isn't placed yet (we're placing the 1st half): avoid merging into a wrong adjacent chest
        if (sneak && clickedFace.getAxis().isHorizontal() && supportState.getBlock() == expected.getBlock()
                && supportState.hasProperty(BlockStateProperties.CHEST_TYPE)
                && supportState.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE
                && supportState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                && supportState.getValue(BlockStateProperties.HORIZONTAL_FACING).getAxis() != clickedFace.getAxis()) {
            return false;
        }
        if (!sneak) {
            BlockPos wrongSidePos = targetPos.relative(partnerDir.getOpposite());
            BlockState wrongSide = level.getBlockState(wrongSidePos);
            if (wrongSide.getBlock() == expected.getBlock()
                    && wrongSide.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                    && wrongSide.getValue(BlockStateProperties.HORIZONTAL_FACING) == wantFacing
                    && wrongSide.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE) {
                return false;
            }
        }
        return true;
    }

    /**
     * True when sneak-clicking the side face of an already-placed double-chest partner:
     * vanilla MC automatically inherits the partner's facing regardless of player yaw!
     */
    public static boolean isPartnerChestSideMerge(ClientLevel level, BlockPos targetPos, BlockState expected,
                                                  BlockPos supportPos, Direction clickedFace, boolean sneak) {
        if (!sneak || !clickedFace.getAxis().isHorizontal()) return false;
        if (!(expected.getBlock() instanceof ChestBlock)
                || !expected.hasProperty(BlockStateProperties.CHEST_TYPE)
                || !expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return false;
        }
        ChestType wantType = expected.getValue(BlockStateProperties.CHEST_TYPE);
        if (wantType == ChestType.SINGLE) return false;
        BlockPos partnerPos = targetPos.relative(ChestBlock.getConnectedDirection(expected));
        if (!supportPos.equals(partnerPos)) return false;

        BlockState partnerState = level.getBlockState(partnerPos);
        return partnerState.getBlock() == expected.getBlock()
                && partnerState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                && partnerState.getValue(BlockStateProperties.HORIZONTAL_FACING) == expected.getValue(BlockStateProperties.HORIZONTAL_FACING)
                && partnerState.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE;
    }

    /**
     * Returns the horizontal direction of a required temporary side support if this block's placement
     * strictly depends on clicking a horizontal neighbor face AND the block can safely survive after
     * removing temporary scaffolding (e.g. sideways Hoppers outputting into open air, End/Lightning Rods, Shulker Boxes).
     */
    public static Direction getRequiredSideSupportDirection(BlockState expected) {
        Block b = expected.getBlock();
        if (b instanceof HopperBlock && expected.hasProperty(BlockStateProperties.FACING_HOPPER)) {
            Direction want = expected.getValue(BlockStateProperties.FACING_HOPPER);
            if (want.getAxis().isHorizontal()) {
                return want;
            }
        }
        if ((b instanceof EndRodBlock || b instanceof LightningRodBlock || b instanceof ShulkerBoxBlock)
                && expected.hasProperty(BlockStateProperties.FACING)) {
            Direction want = expected.getValue(BlockStateProperties.FACING);
            if (want.getAxis().isHorizontal()) {
                return want.getOpposite();
            }
        }
        return null;
    }

    /**
     * True for blocks that stay in place after a temporary Bamboo Scaffolding support block is broken
     * (excludes torches, repeaters, dust, rails, levers, buttons, ladders, lanterns, gravity blocks, etc.).
     */
    public static boolean canSurviveWithoutSupport(BlockState expected) {
        if (isWaterSource(expected) || isLavaSource(expected)) return false;
        Block b = expected.getBlock();
        if (b instanceof BaseTorchBlock
                || b instanceof FaceAttachedHorizontalDirectionalBlock
                || b instanceof DiodeBlock
                || b instanceof RedstoneWireBlock
                || b instanceof BaseRailBlock
                || b instanceof LadderBlock
                || b instanceof LanternBlock
                || b instanceof TripWireHookBlock
                || b instanceof DoorBlock
                || b instanceof CarpetBlock
                || b instanceof BasePressurePlateBlock
                || b instanceof SignBlock
                || b instanceof BannerBlock
                || b instanceof WallSignBlock
                || b instanceof WallBannerBlock
                || b instanceof BellBlock
                || b instanceof CakeBlock
                || b instanceof CandleBlock
                || b instanceof CandleCakeBlock
                || b instanceof AmethystClusterBlock
                || b instanceof CocoaBlock
                || b instanceof FallingBlock
                || b instanceof BushBlock
                || b instanceof VegetationBlock
                || b instanceof GrowingPlantBlock
                || b instanceof VineBlock
                || b instanceof MultifaceBlock
                || b instanceof PointedDripstoneBlock
                || b instanceof BambooStalkBlock
                || b instanceof CactusBlock
                || b instanceof SugarCaneBlock
                || b instanceof BigDripleafBlock
                || b instanceof MossyCarpetBlock
                || b instanceof WallSkullBlock
                || b instanceof BaseCoralWallFanBlock
                || b instanceof SnowLayerBlock
                || b instanceof ScaffoldingBlock
                || expected.is(Blocks.TRIPWIRE)
                || expected.hasProperty(BlockStateProperties.BED_PART)) {
            return false;
        }
        return true;
    }

    /**
     * True ONLY for fragile / non-solid blocks that water washes away or breaks on contact
     * (used by WaterClutchController to avoid landing water near delicate redstone or plants,
     * WITHOUT rejecting solid Sand/Gravel floors, water sources, or blocks above landing feet).
     */
    public static boolean isWaterWashable(BlockState state) {
        if (state.isAir()) return false;
        Block b = state.getBlock();
        return b instanceof RedstoneWireBlock
                || b instanceof DiodeBlock
                || b instanceof BaseTorchBlock
                || b instanceof BaseRailBlock
                || b instanceof LeverBlock
                || b instanceof ButtonBlock
                || b instanceof BasePressurePlateBlock
                || b instanceof CarpetBlock
                || b instanceof TripWireHookBlock
                || state.is(Blocks.TRIPWIRE)
                || b instanceof SnowLayerBlock
                || b instanceof VegetationBlock
                || b instanceof BushBlock
                || b instanceof GrowingPlantBlock
                || b instanceof FlowerPotBlock
                || b instanceof SkullBlock
                || b instanceof WallSkullBlock
                || b instanceof AmethystClusterBlock
                || b instanceof CocoaBlock;
    }

    /**
     * True for blocks whose survival strictly depends on the block above them (so Y+1 must be built
     * before placing/pouring around them).
     */
    public static boolean isCeilingDependent(BlockState state) {
        if (state.hasProperty(BlockStateProperties.HANGING) && state.getValue(BlockStateProperties.HANGING)) {
            return true;
        }
        if (state.hasProperty(BlockStateProperties.ATTACH_FACE)
                && state.getValue(BlockStateProperties.ATTACH_FACE) == AttachFace.CEILING) {
            return true;
        }
        if (state.hasProperty(BlockStateProperties.BELL_ATTACHMENT)
                && state.getValue(BlockStateProperties.BELL_ATTACHMENT) == BellAttachType.CEILING) {
            return true;
        }
        if (state.hasProperty(PointedDripstoneBlock.TIP_DIRECTION)
                && state.getValue(PointedDripstoneBlock.TIP_DIRECTION) == Direction.DOWN) {
            return true;
        }
        Block b = state.getBlock();
        return b instanceof CeilingHangingSignBlock
                || b instanceof HangingRootsBlock
                || b instanceof SporeBlossomBlock;
    }

    /**
     * True for fragile / attached blocks that should be placed after structural solid supports on the same layer.
     */
    public static boolean isFragileOrDependent(BlockState expected) {
        return !canSurviveWithoutSupport(expected);
    }

    public static boolean needsRightClickConfig(BlockState actual, BlockState expected) {
        if (actual.getBlock() != expected.getBlock()) return false;
        Block b = expected.getBlock();

        if (mismatch(actual, expected, BlockStateProperties.ATTACH_FACE)) return false;
        if (mismatch(actual, expected, BlockStateProperties.HALF)) return false;
        boolean ignoreHorizFacing = (b instanceof LeverBlock || b instanceof ButtonBlock)
                && expected.hasProperty(BlockStateProperties.ATTACH_FACE)
                && expected.getValue(BlockStateProperties.ATTACH_FACE) != AttachFace.WALL;
        if (!ignoreHorizFacing && mismatch(actual, expected, BlockStateProperties.HORIZONTAL_FACING)) {
            return false;
        }

        if (b instanceof RepeaterBlock && mismatch(actual, expected, RepeaterBlock.DELAY)) return true;
        if (b instanceof ComparatorBlock && mismatch(actual, expected, ComparatorBlock.MODE)) return true;
        if (b instanceof DaylightDetectorBlock && mismatch(actual, expected, DaylightDetectorBlock.INVERTED)) return true;
        if (b instanceof NoteBlock && mismatch(actual, expected, NoteBlock.NOTE)) return true;
        if (b instanceof LeverBlock && mismatch(actual, expected, LeverBlock.POWERED)) return true;
        if ((b instanceof TrapDoorBlock || b instanceof FenceGateBlock || b instanceof DoorBlock)
                && canOpenByHand(expected)
                && mismatch(actual, expected, BlockStateProperties.OPEN)) {
            return true;
        }
        if (b instanceof RedstoneWireBlock
                && ((isRedstoneDot(expected) && isRedstoneCross(actual))
                || (isRedstoneCross(expected) && isRedstoneDot(actual)))) {
            return true;
        }
        return false;
    }

    private static boolean isRedstoneDot(BlockState st) {
        return st.getBlock() instanceof RedstoneWireBlock
                && st.getValue(RedstoneWireBlock.NORTH) == net.minecraft.world.level.block.state.properties.RedstoneSide.NONE
                && st.getValue(RedstoneWireBlock.SOUTH) == net.minecraft.world.level.block.state.properties.RedstoneSide.NONE
                && st.getValue(RedstoneWireBlock.EAST) == net.minecraft.world.level.block.state.properties.RedstoneSide.NONE
                && st.getValue(RedstoneWireBlock.WEST) == net.minecraft.world.level.block.state.properties.RedstoneSide.NONE;
    }

    private static boolean isRedstoneCross(BlockState st) {
        return st.getBlock() instanceof RedstoneWireBlock
                && st.getValue(RedstoneWireBlock.NORTH) == net.minecraft.world.level.block.state.properties.RedstoneSide.SIDE
                && st.getValue(RedstoneWireBlock.SOUTH) == net.minecraft.world.level.block.state.properties.RedstoneSide.SIDE
                && st.getValue(RedstoneWireBlock.EAST) == net.minecraft.world.level.block.state.properties.RedstoneSide.SIDE
                && st.getValue(RedstoneWireBlock.WEST) == net.minecraft.world.level.block.state.properties.RedstoneSide.SIDE;
    }

    public static boolean canOpenByHand(BlockState state) {
        Block b = state.getBlock();
        if (b instanceof DoorBlock door) {
            return door.type().canOpenByHand();
        }
        if (b instanceof TrapDoorBlock) {
            return !state.is(Blocks.IRON_TRAPDOOR);
        }
        return b instanceof FenceGateBlock;
    }

    public static boolean needsSecondSlab(BlockState actual, BlockState expected) {
        return actual.getBlock() == expected.getBlock()
                && expected.hasProperty(SlabBlock.TYPE)
                && expected.getValue(SlabBlock.TYPE) == SlabType.DOUBLE
                && actual.getValue(SlabBlock.TYPE) != SlabType.DOUBLE;
    }

    /**
     * True when the block matches type/orientation and can be incremented in-place by right-clicking
     * with the same item (candles, sea pickles, turtle eggs, flower beds, snow layers).
     */
    public static boolean needsStackAdd(BlockState actual, BlockState expected) {
        if (actual.getBlock() != expected.getBlock()) return false;
        if (mismatch(actual, expected, BlockStateProperties.HORIZONTAL_FACING)) return false;
        if (expected.hasProperty(CandleBlock.CANDLES) && actual.hasProperty(CandleBlock.CANDLES)) {
            return actual.getValue(CandleBlock.CANDLES) < expected.getValue(CandleBlock.CANDLES);
        }
        if (expected.hasProperty(SeaPickleBlock.PICKLES) && actual.hasProperty(SeaPickleBlock.PICKLES)) {
            return actual.getValue(SeaPickleBlock.PICKLES) < expected.getValue(SeaPickleBlock.PICKLES);
        }
        if (expected.hasProperty(TurtleEggBlock.EGGS) && actual.hasProperty(TurtleEggBlock.EGGS)) {
            return actual.getValue(TurtleEggBlock.EGGS) < expected.getValue(TurtleEggBlock.EGGS);
        }
        if (expected.getBlock() instanceof net.minecraft.world.level.block.SegmentableBlock seg
                && expected.hasProperty(seg.getSegmentAmountProperty())
                && actual.hasProperty(seg.getSegmentAmountProperty())) {
            return actual.getValue(seg.getSegmentAmountProperty()) < expected.getValue(seg.getSegmentAmountProperty());
        }
        if (expected.hasProperty(FlowerBedBlock.AMOUNT) && actual.hasProperty(FlowerBedBlock.AMOUNT)) {
            return actual.getValue(FlowerBedBlock.AMOUNT) < expected.getValue(FlowerBedBlock.AMOUNT);
        }
        if (expected.hasProperty(SnowLayerBlock.LAYERS) && actual.hasProperty(SnowLayerBlock.LAYERS)) {
            return actual.getValue(SnowLayerBlock.LAYERS) < expected.getValue(SnowLayerBlock.LAYERS);
        }
        return false;
    }

    /**
     * True when {@code actual} is the same MultifaceBlock (Glow Lichen, Resin Clump, Sculk Vein)
     * with a strict subset of {@code expected}'s faces so we can add the remaining face(s) in-place.
     */
    public static boolean needsMultifaceAdd(BlockState actual, BlockState expected) {
        if (actual.getBlock() != expected.getBlock() || !(expected.getBlock() instanceof MultifaceBlock)) {
            return false;
        }
        var expFaces = MultifaceBlock.availableFaces(expected);
        var actFaces = MultifaceBlock.availableFaces(actual);
        return actFaces.size() < expFaces.size() && expFaces.containsAll(actFaces);
    }

    public static boolean isMissingMultifaceFace(BlockState actual, BlockState expected, Direction clickedFace) {
        if (!(expected.getBlock() instanceof MultifaceBlock)) return true;
        Direction wallDir = clickedFace.getOpposite();
        if (!MultifaceBlock.availableFaces(expected).contains(wallDir)) return false;
        if (actual.getBlock() == expected.getBlock()) {
            return !MultifaceBlock.availableFaces(actual).contains(wallDir);
        }
        return true;
    }

    public static boolean needsSneakToPlace(BlockState supportState, BlockState expectedToPlace) {
        if (expectedToPlace.hasProperty(BlockStateProperties.CHEST_TYPE)
                && expectedToPlace.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE) {
            return true;
        }
        if (expectedToPlace.getBlock() instanceof CeilingHangingSignBlock
                && expectedToPlace.hasProperty(BlockStateProperties.ATTACHED)
                && expectedToPlace.getValue(BlockStateProperties.ATTACHED)) {
            return true;
        }
        return isInteractiveBlock(supportState);
    }

    /**
     * World-aware sneak requirement check:
     * - Avoids forcing unnecessary crouch on standalone SINGLE chests with no adjacent SINGLE chest.
     * - Automatically enables sneak on non-interactive supports when placing the 1st half of a DOUBLE
     *   chest next to an already-placed SINGLE chest on the wrong side (preventing an accidental wrong merge).
     */
    public static boolean needsSneakToPlace(ClientLevel level, BlockPos targetPos, BlockPos supportPos,
                                            BlockState supportState, Direction clickedFace, BlockState expectedToPlace) {
        if (isInteractiveBlock(supportState)) {
            return true;
        }
        if (expectedToPlace.getBlock() instanceof CeilingHangingSignBlock
                && expectedToPlace.hasProperty(BlockStateProperties.ATTACHED)
                && expectedToPlace.getValue(BlockStateProperties.ATTACHED)) {
            return true;
        }
        if (level != null && targetPos != null
                && expectedToPlace.getBlock() instanceof ChestBlock
                && expectedToPlace.hasProperty(BlockStateProperties.CHEST_TYPE)
                && expectedToPlace.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            ChestType wantType = expectedToPlace.getValue(BlockStateProperties.CHEST_TYPE);
            Direction wantFacing = expectedToPlace.getValue(BlockStateProperties.HORIZONTAL_FACING);
            if (wantType == ChestType.SINGLE) {
                for (Direction d : Direction.Plane.HORIZONTAL) {
                    BlockState nb = level.getBlockState(targetPos.relative(d));
                    if (nb.getBlock() == expectedToPlace.getBlock()
                            && nb.hasProperty(BlockStateProperties.CHEST_TYPE)
                            && nb.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE) {
                        return true;
                    }
                }
                return false;
            }
            // Double chest (LEFT / RIGHT): if partner isn't ready yet and wrong-side has a same-facing SINGLE chest,
            // sneak-clicking a non-interactive support places our 1st half cleanly as SINGLE without wrong-merging!
            Direction partnerDir = ChestBlock.getConnectedDirection(expectedToPlace);
            BlockState partnerState = level.getBlockState(targetPos.relative(partnerDir));
            boolean partnerReady = partnerState.getBlock() == expectedToPlace.getBlock()
                    && partnerState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                    && partnerState.getValue(BlockStateProperties.HORIZONTAL_FACING) == wantFacing
                    && partnerState.hasProperty(BlockStateProperties.CHEST_TYPE)
                    && partnerState.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE;
            if (!partnerReady) {
                BlockState wrongSide = level.getBlockState(targetPos.relative(partnerDir.getOpposite()));
                if (wrongSide.getBlock() == expectedToPlace.getBlock()
                        && wrongSide.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                        && wrongSide.getValue(BlockStateProperties.HORIZONTAL_FACING) == wantFacing
                        && wrongSide.hasProperty(BlockStateProperties.CHEST_TYPE)
                        && wrongSide.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * True when placing / waterlogging {@code expected} at {@code targetPos} is likely to require
     * holding Shift (e.g. clicking an interactive Dropper/Chest/Hopper support face or placing a chest next to another).
     */
    public static boolean mayNeedSneakAt(ClientLevel level, BlockPos targetPos, BlockState expected) {
        if (level == null || targetPos == null || expected == null) return false;
        BlockState actual = level.getBlockState(targetPos);
        if (needsWaterlogging(level, targetPos, actual, expected)) {
            if (!isInteractiveBlock(actual)) return false;
            // Interactive LiquidBlockContainers must be waterlogged by clicking an adjacent block pointing in
            for (Direction d : Direction.values()) {
                BlockState nb = level.getBlockState(targetPos.relative(d));
                if (!nb.canBeReplaced() && needsSneakToPourFluid(nb, false)) {
                    return true;
                }
            }
            return false;
        }
        if (expected.getBlock() instanceof TripWireHookBlock
                && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            BlockPos wallPos = targetPos.relative(expected.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite());
            return isInteractiveBlock(level.getBlockState(wallPos));
        }
        if (expected.getBlock() instanceof CeilingHangingSignBlock
                && expected.hasProperty(BlockStateProperties.ATTACHED)
                && expected.getValue(BlockStateProperties.ATTACHED)) {
            BlockPos abovePos = targetPos.above();
            BlockState aboveState = level.getBlockState(abovePos);
            if (Block.isFaceFull(aboveState.getCollisionShape(level, abovePos), Direction.DOWN)) {
                return true;
            }
        }
        for (Direction d : Direction.values()) {
            BlockPos nbPos = targetPos.relative(d);
            BlockState nb = level.getBlockState(nbPos);
            if (!nb.canBeReplaced() && needsSneakToPlace(level, targetPos, nbPos, nb, d.getOpposite(), expected)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isInteractiveBlock(BlockState state) {
        Block b = state.getBlock();
        return b instanceof BaseEntityBlock
                || b instanceof RedstoneWireBlock
                || b instanceof TrapDoorBlock
                || b instanceof DoorBlock
                || b instanceof FenceGateBlock
                || b instanceof DiodeBlock
                || b instanceof LeverBlock
                || b instanceof ButtonBlock
                || b instanceof NoteBlock
                || b instanceof DaylightDetectorBlock
                || b instanceof CraftingTableBlock
                || b instanceof AnvilBlock
                || b instanceof GrindstoneBlock
                || b instanceof LoomBlock
                || b instanceof StonecutterBlock
                || b instanceof CartographyTableBlock
                || b instanceof SmithingTableBlock
                || b instanceof EnchantingTableBlock
                || b instanceof AbstractCauldronBlock
                || b instanceof ComposterBlock
                || b instanceof CakeBlock
                || b instanceof FlowerPotBlock
                || b instanceof RespawnAnchorBlock
                || b instanceof DragonEggBlock
                || b instanceof CandleBlock
                || b instanceof CandleCakeBlock
                || b instanceof SweetBerryBushBlock
                || b instanceof net.minecraft.world.level.block.AbstractBedBlock
                || state.hasProperty(BlockStateProperties.BED_PART);
    }

    /**
     * True if placing {@code expected} CANNOT be satisfied by clicking the top ({@code UP}) face of
     * {@code pos.below()}, and instead requires a horizontal side support (or ceiling support).
     */
    public static boolean requiresSideOrCeilingFaceForLook(BlockState expected) {
        if (wantsTopHalf(expected) || getRequiredSideSupportDirection(expected) != null) {
            return true;
        }
        if (expected.hasProperty(BlockStateProperties.AXIS)
                && expected.getValue(BlockStateProperties.AXIS) != Direction.Axis.Y) {
            return true;
        }
        Block b = expected.getBlock();
        if (b instanceof ObserverBlock && expected.hasProperty(BlockStateProperties.FACING)) {
            return expected.getValue(BlockStateProperties.FACING) == Direction.UP;
        }
        if ((b instanceof PistonBaseBlock || b instanceof DispenserBlock
                || b instanceof DropperBlock || b instanceof BarrelBlock)
                && expected.hasProperty(BlockStateProperties.FACING)) {
            return expected.getValue(BlockStateProperties.FACING) == Direction.DOWN;
        }
        if (b instanceof CrafterBlock && expected.hasProperty(BlockStateProperties.ORIENTATION)) {
            return expected.getValue(BlockStateProperties.ORIENTATION).front() == Direction.DOWN;
        }
        if ((b instanceof EndRodBlock || b instanceof LightningRodBlock
                || b instanceof ShulkerBoxBlock || b instanceof AmethystClusterBlock)
                && expected.hasProperty(BlockStateProperties.FACING)) {
            return expected.getValue(BlockStateProperties.FACING) != Direction.UP;
        }
        if (b instanceof CocoaBlock || b instanceof WallTorchBlock || b instanceof RedstoneWallTorchBlock
                || b instanceof LadderBlock || b instanceof TripWireHookBlock || b instanceof WallSignBlock
                || b instanceof WallBannerBlock || b instanceof WallSkullBlock
                || b instanceof BaseCoralWallFanBlock || b instanceof WallHangingSignBlock) {
            return true;
        }
        if (expected.hasProperty(BlockStateProperties.ATTACH_FACE)
                && expected.getValue(BlockStateProperties.ATTACH_FACE) != AttachFace.FLOOR) {
            return true;
        }
        if (expected.hasProperty(BlockStateProperties.HANGING) && expected.getValue(BlockStateProperties.HANGING)) {
            return true;
        }
        if (expected.hasProperty(BlockStateProperties.BELL_ATTACHMENT)
                && expected.getValue(BlockStateProperties.BELL_ATTACHMENT) != BellAttachType.FLOOR) {
            return true;
        }
        return false;
    }

    /**
     * True when {@code pos} has at least one existing non-replaceable neighbor that could host a valid
     * click face for placing {@code expected}. If false while {@code pos} only rests on {@code pos.below()},
     * {@link #needsHorizontalSupport} returns true so ScaffoldController can stack a temporary side anchor.
     */
    public static boolean hasValidPlacementSupport(ClientLevel level, BlockPos pos, BlockState expected) {
        if (level == null || pos == null || expected == null) return false;
        if (getRequiredSideSupportDirection(expected) != null) {
            Direction reqDir = getRequiredSideSupportDirection(expected);
            return !level.getBlockState(pos.relative(reqDir)).canBeReplaced();
        }
        if (!requiresSideOrCeilingFaceForLook(expected)) {
            for (Direction d : Direction.values()) {
                if (!level.getBlockState(pos.relative(d)).canBeReplaced()) return true;
            }
            return false;
        }
        for (Direction d : Direction.values()) {
            if (d == Direction.DOWN) continue;
            if (!level.getBlockState(pos.relative(d)).canBeReplaced()) return true;
        }
        return false;
    }

    public static boolean needsHorizontalSupport(ClientLevel level, BlockPos pos, BlockState expected) {
        return !hasValidPlacementSupport(level, pos, expected)
                && canSurviveWithoutSupport(expected)
                && !wantsTopHalf(expected);
    }

    public static boolean wantsTopHalf(BlockState expected) {
        return (expected.hasProperty(BlockStateProperties.HALF) && expected.getValue(BlockStateProperties.HALF) == Half.TOP)
                || (expected.hasProperty(SlabBlock.TYPE) && expected.getValue(SlabBlock.TYPE) == SlabType.TOP);
    }

    public static boolean wantsBottomHalf(BlockState expected) {
        return (expected.hasProperty(BlockStateProperties.HALF) && expected.getValue(BlockStateProperties.HALF) == Half.BOTTOM)
                || (expected.hasProperty(SlabBlock.TYPE) && expected.getValue(SlabBlock.TYPE) == SlabType.BOTTOM);
    }

    /**
     * Planning validator: checks predicted look directions from eye -> aimPoint with a clean
     * 1.15x margin so we never pick razor-thin 45-degree borderline angles that flip on micro-drift.
     */
    public static boolean matchesPlacementRule(BlockState expected, Direction clickedFace, Vec3 eye, Vec3 aimPoint) {
        return matchesPlacementRule(null, null, null, expected, clickedFace, eye, aimPoint);
    }

    /**
     * Level-aware placement validator: checks predicted look directions from eye -> aimPoint
     * plus MC 26.3 getNearestLookingDirections() wall/standing competition when level/targetPos are supplied.
     */
    public static boolean matchesPlacementRule(ClientLevel level, BlockPos targetPos, BlockState supportState,
                                               BlockState expected, Direction clickedFace, Vec3 eye, Vec3 aimPoint) {
        Direction look6 = confidentLook6Way(eye, aimPoint);
        if (look6 == null && uses6WayLook(expected)) return false;
        if (look6 == null) look6 = nearestLook6Way(eye, aimPoint);

        Direction lookHoriz = horizontalLook(eye, aimPoint);
        if (expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                && getRequiredSideSupportDirection(expected) == null
                && !(expected.getBlock() instanceof TrapDoorBlock && clickedFace.getAxis().isHorizontal())) {
            double ax = Math.abs(aimPoint.x - eye.x);
            double az = Math.abs(aimPoint.z - eye.z);
            double hi = Math.max(ax, az);
            double lo = Math.min(ax, az);
            // Avoid razor-thin 45° diagonal aims where tiny micro-drift flips player.getDirection()
            double margin = (expected.getBlock() instanceof ChestBlock) ? 1.06 : 1.04;
            if (hi < 0.06 || hi <= lo * margin) {
                return false;
            }
        }
        if (expected.getBlock() instanceof EndRodBlock
                && supportState != null && supportState.is(expected.getBlock())
                && supportState.hasProperty(BlockStateProperties.FACING)
                && supportState.getValue(BlockStateProperties.FACING) == clickedFace
                && expected.hasProperty(BlockStateProperties.FACING)) {
            // MC 26.3 EndRodBlock flips facing to clickedFace.getOpposite() when placed on another EndRod
            // pointing in clickedFace!
            return expected.getValue(BlockStateProperties.FACING) == clickedFace.getOpposite();
        }
        if (!matchesDirections(expected, clickedFace, look6, lookHoriz)) {
            return false;
        }
        float aimYaw = (float) (Math.toDegrees(Math.atan2(aimPoint.z - eye.z, aimPoint.x - eye.x)) - 90.0);
        if (!matchesRotation16(expected, aimYaw)) {
            return false;
        }
        if (level != null && targetPos != null && !matchesDoorHinge(level, targetPos, expected, aimPoint)) {
            return false;
        }
        if (level != null && targetPos != null && !matchesWorldAttachCompetition(level, targetPos, expected, eye, aimPoint)) {
            return false;
        }
        return true;
    }

    /**
     * Exact replica of vanilla Minecraft's {@code DoorBlock.getHinge()} so single & double doors
     * automatically click the CW/CCW half needed to produce the exact LEFT or RIGHT hinge!
     */
    public static boolean matchesDoorHinge(ClientLevel level, BlockPos targetPos, BlockState expected, Vec3 clickLoc) {
        if (level == null || targetPos == null || clickLoc == null) return true;
        if (!(expected.getBlock() instanceof DoorBlock)
                || !expected.hasProperty(BlockStateProperties.DOOR_HINGE)
                || !expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return true;
        }
        var wantHinge = expected.getValue(BlockStateProperties.DOOR_HINGE);
        Direction facing = expected.getValue(BlockStateProperties.HORIZONTAL_FACING);
        Direction ccw = facing.getCounterClockWise();
        Direction cw = facing.getClockWise();

        BlockPos ccwPos = targetPos.relative(ccw);
        BlockPos cwPos = targetPos.relative(cw);
        int score = (level.getBlockState(ccwPos).isCollisionShapeFullBlock(level, ccwPos) ? -1 : 0)
                + (level.getBlockState(ccwPos.above()).isCollisionShapeFullBlock(level, ccwPos.above()) ? -1 : 0)
                + (level.getBlockState(cwPos).isCollisionShapeFullBlock(level, cwPos) ? 1 : 0)
                + (level.getBlockState(cwPos.above()).isCollisionShapeFullBlock(level, cwPos.above()) ? 1 : 0);

        BlockState ccwState = level.getBlockState(ccwPos);
        BlockState cwState = level.getBlockState(cwPos);
        boolean leftDoor = ccwState.is(expected.getBlock())
                && ccwState.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && ccwState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER;
        boolean rightDoor = cwState.is(expected.getBlock())
                && cwState.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && cwState.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER;

        net.minecraft.world.level.block.state.properties.DoorHingeSide predicted;
        if ((!leftDoor || rightDoor) && score <= 0) {
            if ((!rightDoor || leftDoor) && score >= 0) {
                int sx = facing.getStepX();
                int sz = facing.getStepZ();
                double fx = clickLoc.x - targetPos.getX();
                double fz = clickLoc.z - targetPos.getZ();
                predicted = ((sx < 0 && fz < 0.5) || (sx > 0 && fz > 0.5) || (sz < 0 && fx > 0.5) || (sz > 0 && fx < 0.5))
                        ? net.minecraft.world.level.block.state.properties.DoorHingeSide.RIGHT
                        : net.minecraft.world.level.block.state.properties.DoorHingeSide.LEFT;
            } else {
                predicted = net.minecraft.world.level.block.state.properties.DoorHingeSide.LEFT;
            }
        } else {
            predicted = net.minecraft.world.level.block.state.properties.DoorHingeSide.RIGHT;
        }
        return predicted == wantHinge;
    }

    /**
     * Exact pre-click verification using Minecraft's OWN live Direction.orderedByNearest(player)
     * and player.getDirection()! Guarantees 100% agreement with the Minecraft server before clicking.
     */
    public static boolean willLivePlayerPlaceCorrectly(LocalPlayer player, BlockState expected, Direction clickedFace) {
        Direction[] ordered = Direction.orderedByNearest(player);
        Direction liveLook6 = ordered.length > 0 ? ordered[0] : player.getDirection();
        Direction liveHoriz = player.getDirection();
        return matchesDirections(expected, clickedFace, liveLook6, liveHoriz)
                && matchesRotation16(expected, player.getYRot());
    }

    private static boolean matchesRotation16(BlockState expected, float playerYaw) {
        if (!expected.hasProperty(BlockStateProperties.ROTATION_16)) return true;
        Block b = expected.getBlock();
        if (!(b instanceof StandingSignBlock || b instanceof BannerBlock || b instanceof SkullBlock)) return true;
        int wantSeg = expected.getValue(BlockStateProperties.ROTATION_16);
        int predSeg = (b instanceof SkullBlock)
                ? RotationSegment.convertToSegment(playerYaw)
                : RotationSegment.convertToSegment(playerYaw + 180.0f);
        return predSeg == wantSeg;
    }

    private static boolean matchesWorldAttachCompetition(ClientLevel level, BlockPos targetPos, BlockState expected,
                                                         Vec3 eye, Vec3 aimPoint) {
        Block b = expected.getBlock();
        Vec3 dir = aimPoint.subtract(eye);
        double len = dir.length();
        if (len <= 1.0e-5) return true;
        double vx = dir.x / len, vy = dir.y / len, vz = dir.z / len;
        double downDot = -vy;

        // Floor Torch / Floor Redstone Torch vs adjacent wall torches: StandingAndWallBlockItem iterates
        // orderedByNearest(player) skipping UP. Only reject if a sturdy horizontal wall beats DOWN!
        if (b instanceof BaseTorchBlock && !expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos wallPos = targetPos.relative(d);
                if (level.getBlockState(wallPos).isFaceSturdy(level, wallPos, d.getOpposite())) {
                    double wallDot = vx * d.getStepX() + vz * d.getStepZ();
                    if (wallDot >= downDot - 0.06) {
                        return false;
                    }
                }
            }
            return true;
        }

        // Standing floor Sign / Banner / Skull vs adjacent Wall variant
        if (b instanceof StandingSignBlock || b instanceof BannerBlock || b instanceof SkullBlock) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos wallPos = targetPos.relative(d);
                if (!level.getBlockState(wallPos).canBeReplaced()) {
                    double wallDot = vx * d.getStepX() + vz * d.getStepZ();
                    if (wallDot >= downDot - 0.06) {
                        return false;
                    }
                }
            }
            return true;
        }

        // Ceiling Hanging Sign vs adjacent Wall Hanging Sign (StandingAndWallBlockItem skips DOWN)
        if (b instanceof CeilingHangingSignBlock) {
            double upDot = vy;
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos wallPos = targetPos.relative(d);
                if (level.getBlockState(wallPos).isFaceSturdy(level, wallPos, d.getOpposite())) {
                    double wallDot = vx * d.getStepX() + vz * d.getStepZ();
                    if (wallDot >= upDot - 0.06) {
                        return false;
                    }
                }
            }
            return true;
        }

        // Wall variants (Sign, Torch, Banner, Skull, TripWireHook, CoralFan, HangingSign): ensure our target
        // wall direction beats any competing sturdy wall AND (for StandingAndWallBlockItem) beats DOWN/UP!
        if ((b instanceof WallTorchBlock || b instanceof RedstoneWallTorchBlock || b instanceof WallSignBlock
                || b instanceof WallBannerBlock || b instanceof WallSkullBlock || b instanceof TripWireHookBlock
                || b instanceof BaseCoralWallFanBlock || b instanceof WallHangingSignBlock)
                && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            Direction wantWallDir = expected.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite();
            double wantDot = vx * wantWallDir.getStepX() + vz * wantWallDir.getStepZ();
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (d == wantWallDir) continue;
                BlockPos otherWall = targetPos.relative(d);
                if (level.getBlockState(otherWall).isFaceSturdy(level, otherWall, d.getOpposite())) {
                    double otherDot = vx * d.getStepX() + vz * d.getStepZ();
                    if (otherDot >= wantDot - 0.06) {
                        return false;
                    }
                }
            }
            if (b instanceof WallHangingSignBlock) {
                BlockPos ceilPos = targetPos.above();
                if (!level.getBlockState(ceilPos).canBeReplaced() && vy >= wantDot - 0.06) {
                    return false;
                }
            } else if (!(b instanceof TripWireHookBlock || b instanceof BaseCoralWallFanBlock)) {
                BlockPos floorPos = targetPos.below();
                if (!level.getBlockState(floorPos).canBeReplaced() && downDot >= wantDot - 0.06) {
                    return false;
                }
            }
        }
        return true;
    }

    public static boolean uses6WayLook(BlockState state) {
        Block b = state.getBlock();
        return b instanceof ObserverBlock || b instanceof PistonBaseBlock
                || b instanceof DispenserBlock || b instanceof DropperBlock
                || b instanceof BarrelBlock || b instanceof CrafterBlock;
    }

    public static boolean requiresUpwardLook6Way(BlockState expected) {
        Block b = expected.getBlock();
        if (b instanceof ObserverBlock && expected.hasProperty(BlockStateProperties.FACING)) {
            return expected.getValue(BlockStateProperties.FACING) == Direction.UP;
        }
        if ((b instanceof PistonBaseBlock || b instanceof DispenserBlock
                || b instanceof DropperBlock || b instanceof BarrelBlock)
                && expected.hasProperty(BlockStateProperties.FACING)) {
            return expected.getValue(BlockStateProperties.FACING) == Direction.DOWN;
        }
        return b instanceof CrafterBlock
                && expected.hasProperty(BlockStateProperties.ORIENTATION)
                && expected.getValue(BlockStateProperties.ORIENTATION).front() == Direction.DOWN;
    }

    public static boolean requiresDownwardLook6Way(BlockState expected) {
        Block b = expected.getBlock();
        if (b instanceof ObserverBlock && expected.hasProperty(BlockStateProperties.FACING)) {
            return expected.getValue(BlockStateProperties.FACING) == Direction.DOWN;
        }
        if ((b instanceof PistonBaseBlock || b instanceof DispenserBlock
                || b instanceof DropperBlock || b instanceof BarrelBlock)
                && expected.hasProperty(BlockStateProperties.FACING)) {
            return expected.getValue(BlockStateProperties.FACING) == Direction.UP;
        }
        return b instanceof CrafterBlock
                && expected.hasProperty(BlockStateProperties.ORIENTATION)
                && expected.getValue(BlockStateProperties.ORIENTATION).front() == Direction.UP;
    }

    public static boolean usesDirectionalPlacement(BlockState expected) {
        return uses6WayLook(expected)
                || expected.getBlock() instanceof BaseRailBlock
                || expected.hasProperty(BlockStateProperties.AXIS)
                || expected.hasProperty(BlockStateProperties.FACING)
                || expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING);
    }

    /**
     * Returns the preferred horizontal side (from {@code targetPos} toward the player) where standing
     * satisfies this block's facing/attachment rule, or {@code null} when omnidirectional / vertical-only.
     * Used by vantage planners to prioritize the valid hemisphere BEFORE raycast caps!
     */
    public static Direction getPreferredStandingDirection(ClientLevel level, BlockPos targetPos, BlockState expected) {
        if (expected == null) return null;
        Block b = expected.getBlock();

        if (b instanceof ChestBlock
                && expected.hasProperty(BlockStateProperties.CHEST_TYPE)
                && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            ChestType wantType = expected.getValue(BlockStateProperties.CHEST_TYPE);
            Direction wantFacing = expected.getValue(BlockStateProperties.HORIZONTAL_FACING);
            if (wantType != ChestType.SINGLE && level != null && targetPos != null) {
                Direction partnerDir = ChestBlock.getConnectedDirection(expected);
                BlockState partnerState = level.getBlockState(targetPos.relative(partnerDir));
                boolean partnerReady = partnerState.getBlock() == b
                        && partnerState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                        && partnerState.getValue(BlockStateProperties.HORIZONTAL_FACING) == wantFacing
                        && partnerState.hasProperty(BlockStateProperties.CHEST_TYPE)
                        && partnerState.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE;
                if (partnerReady) {
                    return partnerDir.getOpposite();
                }
            }
            return wantFacing;
        }

        if (b instanceof HopperBlock && expected.hasProperty(BlockStateProperties.FACING_HOPPER)) {
            Direction want = expected.getValue(BlockStateProperties.FACING_HOPPER);
            return want.getAxis().isHorizontal() ? want.getOpposite() : null;
        }

        if (b instanceof CrafterBlock && expected.hasProperty(BlockStateProperties.ORIENTATION)) {
            Direction front = expected.getValue(BlockStateProperties.ORIENTATION).front();
            return front.getAxis().isHorizontal() ? front : null;
        }

        if (b instanceof ObserverBlock && expected.hasProperty(BlockStateProperties.FACING)) {
            Direction want = expected.getValue(BlockStateProperties.FACING);
            return want.getAxis().isHorizontal() ? want.getOpposite() : null;
        }

        if ((b instanceof PistonBaseBlock || b instanceof DispenserBlock
                || b instanceof DropperBlock || b instanceof BarrelBlock)
                && expected.hasProperty(BlockStateProperties.FACING)) {
            Direction want = expected.getValue(BlockStateProperties.FACING);
            return want.getAxis().isHorizontal() ? want : null;
        }

        if ((b instanceof EndRodBlock || b instanceof LightningRodBlock
                || b instanceof ShulkerBoxBlock || b instanceof AmethystClusterBlock)
                && expected.hasProperty(BlockStateProperties.FACING)) {
            Direction want = expected.getValue(BlockStateProperties.FACING);
            return want.getAxis().isHorizontal() ? want : null;
        }

        if (b instanceof CocoaBlock && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return expected.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite();
        }

        if (b instanceof FaceAttachedHorizontalDirectionalBlock
                && expected.hasProperty(BlockStateProperties.ATTACH_FACE)
                && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            AttachFace attach = expected.getValue(BlockStateProperties.ATTACH_FACE);
            Direction want = expected.getValue(BlockStateProperties.HORIZONTAL_FACING);
            if (attach == AttachFace.WALL) return want;
            if (b instanceof LeverBlock || b instanceof ButtonBlock) return null;
            if (b instanceof GrindstoneBlock) return want.getOpposite();
            return want;
        }

        if (b instanceof BellBlock && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return expected.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite();
        }

        if (expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            Direction want = expected.getValue(BlockStateProperties.HORIZONTAL_FACING);
            if (b instanceof StairBlock || b instanceof DoorBlock || b instanceof FenceGateBlock
                    || b instanceof CampfireBlock || b instanceof DecoratedPotBlock
                    || b instanceof CalibratedSculkSensorBlock
                    || expected.hasProperty(BlockStateProperties.BED_PART)) {
                return want.getOpposite();
            }
            if (b instanceof AnvilBlock) {
                return want.getClockWise();
            }
            return want;
        }

        if (expected.hasProperty(BlockStateProperties.FACING)) {
            Direction want = expected.getValue(BlockStateProperties.FACING);
            return want.getAxis().isHorizontal() ? want : null;
        }

        return null;
    }

    private static boolean matchesDirections(BlockState expected, Direction clickedFace, Direction look6, Direction lookHoriz) {
        Block b = expected.getBlock();

        if (b instanceof HopperBlock && expected.hasProperty(BlockStateProperties.FACING_HOPPER)) {
            Direction want = expected.getValue(BlockStateProperties.FACING_HOPPER);
            if (want == Direction.DOWN) {
                return clickedFace == Direction.UP || clickedFace == Direction.DOWN;
            }
            return clickedFace == want.getOpposite();
        }

        if (b instanceof CrafterBlock && expected.hasProperty(BlockStateProperties.ORIENTATION)) {
            FrontAndTop want = expected.getValue(BlockStateProperties.ORIENTATION);
            if (look6.getOpposite() != want.front()) return false;
            if (want.front() == Direction.UP) return lookHoriz == want.top();
            if (want.front() == Direction.DOWN) return lookHoriz.getOpposite() == want.top();
            return true;
        }

        if (b instanceof ObserverBlock && expected.hasProperty(BlockStateProperties.FACING)) {
            return look6 == expected.getValue(BlockStateProperties.FACING);
        }

        if ((b instanceof PistonBaseBlock || b instanceof DispenserBlock
                || b instanceof DropperBlock || b instanceof BarrelBlock)
                && expected.hasProperty(BlockStateProperties.FACING)) {
            return look6.getOpposite() == expected.getValue(BlockStateProperties.FACING);
        }

        if ((b instanceof EndRodBlock || b instanceof LightningRodBlock
                || b instanceof ShulkerBoxBlock || b instanceof AmethystClusterBlock)
                && expected.hasProperty(BlockStateProperties.FACING)) {
            return clickedFace == expected.getValue(BlockStateProperties.FACING);
        }

        if (b instanceof WallTorchBlock || b instanceof RedstoneWallTorchBlock
                || b instanceof LadderBlock || b instanceof TripWireHookBlock
                || b instanceof WallSignBlock || b instanceof WallBannerBlock
                || b instanceof WallSkullBlock || b instanceof BaseCoralWallFanBlock
                || b instanceof WallHangingSignBlock) {
            if (expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                return clickedFace == expected.getValue(BlockStateProperties.HORIZONTAL_FACING);
            }
        }

        if (b instanceof BaseTorchBlock && !expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return clickedFace == Direction.UP;
        }

        if (b instanceof StandingSignBlock || b instanceof BannerBlock || b instanceof SkullBlock) {
            if (clickedFace != Direction.UP) return false;
            if (expected.hasProperty(BlockStateProperties.ROTATION_16)) {
                int wantSeg = expected.getValue(BlockStateProperties.ROTATION_16);
                float wantPlayerYaw = Mth.wrapDegrees(RotationSegment.convertToDegrees(wantSeg) - 180.0f);
                if (Math.abs(Mth.wrapDegrees(lookHoriz.toYRot() - wantPlayerYaw)) > 65.0f) {
                    return false;
                }
            }
            return true;
        }

        if (b instanceof CeilingHangingSignBlock) {
            return clickedFace == Direction.DOWN;
        }

        if (b instanceof LanternBlock && expected.hasProperty(BlockStateProperties.HANGING)) {
            return expected.getValue(BlockStateProperties.HANGING)
                    ? clickedFace == Direction.DOWN
                    : clickedFace == Direction.UP;
        }

        if (b instanceof BellBlock && expected.hasProperty(BlockStateProperties.BELL_ATTACHMENT)
                && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            BellAttachType attach = expected.getValue(BlockStateProperties.BELL_ATTACHMENT);
            Direction want = expected.getValue(BlockStateProperties.HORIZONTAL_FACING);
            if (attach == BellAttachType.FLOOR) {
                return clickedFace == Direction.UP && lookHoriz == want;
            }
            if (attach == BellAttachType.CEILING) {
                return clickedFace == Direction.DOWN && lookHoriz == want;
            }
            return clickedFace == want.getOpposite();
        }

        if (b instanceof FaceAttachedHorizontalDirectionalBlock
                && expected.hasProperty(BlockStateProperties.ATTACH_FACE)
                && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            AttachFace face = expected.getValue(BlockStateProperties.ATTACH_FACE);
            Direction wantDir = expected.getValue(BlockStateProperties.HORIZONTAL_FACING);
            if (face == AttachFace.WALL) {
                return clickedFace == wantDir;
            }
            if (face == AttachFace.FLOOR) {
                if (clickedFace != Direction.UP) return false;
                if (b instanceof LeverBlock || b instanceof ButtonBlock) return true;
                if (b instanceof GrindstoneBlock) return lookHoriz == wantDir;
                return lookHoriz == wantDir.getOpposite();
            }
            if (face == AttachFace.CEILING) {
                if (clickedFace != Direction.DOWN) return false;
                if (b instanceof LeverBlock || b instanceof ButtonBlock) return true;
                if (b instanceof GrindstoneBlock) return lookHoriz == wantDir;
                return lookHoriz == wantDir.getOpposite();
            }
            return true;
        }

        if (b instanceof CocoaBlock && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return clickedFace == expected.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite();
        }

        if (expected.hasProperty(BlockStateProperties.AXIS)) {
            return clickedFace.getAxis() == expected.getValue(BlockStateProperties.AXIS);
        }

        if (b instanceof BaseRailBlock) {
            RailShape shape = null;
            if (expected.hasProperty(BlockStateProperties.RAIL_SHAPE_STRAIGHT)) {
                shape = expected.getValue(BlockStateProperties.RAIL_SHAPE_STRAIGHT);
            } else if (expected.hasProperty(BlockStateProperties.RAIL_SHAPE)) {
                shape = expected.getValue(BlockStateProperties.RAIL_SHAPE);
            }
            if (shape == RailShape.NORTH_SOUTH || shape == RailShape.ASCENDING_NORTH || shape == RailShape.ASCENDING_SOUTH) {
                return lookHoriz.getAxis() == Direction.Axis.Z;
            }
            if (shape == RailShape.EAST_WEST || shape == RailShape.ASCENDING_EAST || shape == RailShape.ASCENDING_WEST) {
                return lookHoriz.getAxis() == Direction.Axis.X;
            }
            return true;
        }

        if (b instanceof TrapDoorBlock && expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            Direction want = expected.getValue(BlockStateProperties.HORIZONTAL_FACING);
            if (wantsTopHalf(expected) && clickedFace == Direction.UP) return false;
            if (wantsBottomHalf(expected) && clickedFace == Direction.DOWN) return false;
            if (clickedFace.getAxis().isHorizontal()) {
                return clickedFace == want;
            }
            return lookHoriz == want.getOpposite();
        }

        if (wantsTopHalf(expected) && clickedFace == Direction.UP) return false;
        if (wantsBottomHalf(expected) && clickedFace == Direction.DOWN) return false;

        if (expected.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            Direction want = expected.getValue(BlockStateProperties.HORIZONTAL_FACING);
            if (b instanceof StairBlock || b instanceof DoorBlock || b instanceof FenceGateBlock
                    || b instanceof CampfireBlock || b instanceof DecoratedPotBlock
                    || b instanceof CalibratedSculkSensorBlock
                    || expected.hasProperty(BlockStateProperties.BED_PART)) {
                return lookHoriz == want;
            }
            if (b instanceof AnvilBlock) {
                return lookHoriz == want.getCounterClockWise();
            }
            return lookHoriz == want.getOpposite();
        }

        if (b instanceof MultifaceBlock) {
            return MultifaceBlock.availableFaces(expected).contains(clickedFace.getOpposite());
        }

        if (expected.hasProperty(BlockStateProperties.FACING)) {
            return look6.getOpposite() == expected.getValue(BlockStateProperties.FACING);
        }

        return true;
    }

    /**
     * Returns the dominant 6-way direction ONLY if it wins by at least 15% over the runner-up axis
     * (prevents picking borderline 45-degree angles that flip on slight movement).
     */
    private static Direction confidentLook6Way(Vec3 eye, Vec3 aimPoint) {
        double dx = aimPoint.x - eye.x;
        double dy = aimPoint.y - eye.y;
        double dz = aimPoint.z - eye.z;
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        double margin = 1.07;

        if (ay > ax * margin && ay > az * margin) {
            return dy >= 0 ? Direction.UP : Direction.DOWN;
        }
        if (ax > ay * margin && ax > az * margin) {
            return dx >= 0 ? Direction.EAST : Direction.WEST;
        }
        if (az > ay * margin && az > ax * margin) {
            return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
        }
        return null;
    }

    public static Direction nearestLook6Way(Vec3 eye, Vec3 aimPoint) {
        double dx = aimPoint.x - eye.x;
        double dy = aimPoint.y - eye.y;
        double dz = aimPoint.z - eye.z;
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (ay >= ax && ay >= az) {
            return dy >= 0 ? Direction.UP : Direction.DOWN;
        }
        if (ax >= az) {
            return dx >= 0 ? Direction.EAST : Direction.WEST;
        }
        return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
    }

    public static Direction horizontalLook(Vec3 eye, Vec3 aimPoint) {
        double dx = aimPoint.x - eye.x;
        double dz = aimPoint.z - eye.z;
        if (Math.abs(dx) > Math.abs(dz)) {
            return dx > 0 ? Direction.EAST : Direction.WEST;
        }
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    /**
     * Architectural & redstone topological build phase for human-like ordering:
     * 0 = load-bearing structural solids (stone, bricks, logs, full opaque blocks)
     * 1 = architectural shapes, glass, doors, stairs, slabs, containers
     * 2 = passive redstone conductors & rail beds (redstone dust, rails, slime/honey, lamps)
     * 3 = directional / stateful redstone mechanisms (repeaters, comparators, observers, hoppers, pistons, crafters)
     * 4 = fragile attachments, trim, & live power triggers (torches, levers, buttons, pressure plates, tripwires, signs, carpets)
     */
    public static int getBuildPhasePriority(BlockState state) {
        if (state == null || state.isAir()) return 0;
        Block b = state.getBlock();

        // Phase 4: fragile attachments, decorative trim, and live power triggers last
        if (isFragileOrDependent(state)
                || b instanceof BaseTorchBlock
                || b instanceof RedstoneWallTorchBlock
                || b instanceof LeverBlock
                || b instanceof ButtonBlock
                || b instanceof BasePressurePlateBlock
                || b instanceof SignBlock
                || b instanceof BannerBlock
                || b instanceof CarpetBlock
                || b instanceof BellBlock
                || b instanceof LanternBlock
                || b instanceof CandleBlock
                || state.is(Blocks.TNT)
                || state.is(Blocks.TRIPWIRE)
                || state.is(Blocks.SCULK_SENSOR)
                || b instanceof CalibratedSculkSensorBlock) {
            return 4;
        }

        // Phase 3: directional / stateful redstone logic & actuators
        if (b instanceof DiodeBlock
                || b instanceof RepeaterBlock
                || b instanceof ComparatorBlock
                || b instanceof ObserverBlock
                || b instanceof HopperBlock
                || b instanceof DispenserBlock
                || b instanceof DropperBlock
                || b instanceof CrafterBlock
                || b instanceof NoteBlock
                || b instanceof DaylightDetectorBlock
                || b instanceof net.minecraft.world.level.block.piston.PistonBaseBlock) {
            return 3;
        }

        // Phase 2: passive redstone conductors & rail tracks
        if (b instanceof RedstoneWireBlock
                || b instanceof BaseRailBlock
                || state.is(Blocks.REDSTONE_BLOCK)
                || state.is(Blocks.REDSTONE_LAMP)
                || state.is(Blocks.TARGET)
                || state.is(Blocks.SLIME_BLOCK)
                || state.is(Blocks.HONEY_BLOCK)) {
            return 2;
        }

        // Phase 1: architectural shaped blocks, doors, containers, and utility blocks
        if (b instanceof StairBlock
                || b instanceof SlabBlock
                || b instanceof DoorBlock
                || b instanceof FenceGateBlock
                || b instanceof ChestBlock
                || b instanceof BarrelBlock
                || b instanceof ShulkerBoxBlock
                || b instanceof BaseEntityBlock
                || b instanceof AnvilBlock
                || b instanceof ComposterBlock
                || b instanceof AbstractCauldronBlock
                || b instanceof ScaffoldingBlock
                || !state.canOcclude()) {
            return 1;
        }

        // Phase 0: solid structural foundation/wall/pillar blocks
        return 0;
    }

    /**
     * Estimates the effective clickable face radius (in blocks) for Fitts' Law aim duration scaling.
     * Thin/small faces (panes, levers, buttons, repeaters, torches) return smaller radii so aiming
     * naturally slows and steadies more carefully than on full solid block faces.
     */
    public static double estimateAimTargetRadius(ClientLevel level, BlockPos clickedPos, Direction clickedFace) {
        if (level == null || clickedPos == null || clickedFace == null) return 0.44;
        BlockState state = level.getBlockState(clickedPos);
        net.minecraft.world.phys.shapes.VoxelShape shape = state.getShape(level, clickedPos);
        if (shape.isEmpty()) return 0.44;
        net.minecraft.world.phys.AABB box = shape.bounds();
        double wx = box.maxX - box.minX;
        double wy = box.maxY - box.minY;
        double wz = box.maxZ - box.minZ;
        double minFaceSpan = switch (clickedFace.getAxis()) {
            case Y -> Math.min(wx, wz);
            case X -> Math.min(wy, wz);
            case Z -> Math.min(wx, wy);
        };
        return Mth.clamp(minFaceSpan * 0.46, 0.10, 0.46);
    }

    private static <T extends Comparable<T>> boolean mismatch(
            BlockState actual, BlockState expected,
            net.minecraft.world.level.block.state.properties.Property<T> prop) {
        return expected.hasProperty(prop) && actual.hasProperty(prop)
                && !actual.getValue(prop).equals(expected.getValue(prop));
    }
}