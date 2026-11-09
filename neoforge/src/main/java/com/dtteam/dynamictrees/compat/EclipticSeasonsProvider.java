package com.dtteam.dynamictrees.compat;

import com.dtteam.dynamictrees.api.season.SeasonProvider;
import com.dtteam.dynamictrees.systems.season.*;
import com.teamtea.eclipticseasons.EclipticSeasons;
import com.teamtea.eclipticseasons.api.EclipticSeasonsApi;
import com.teamtea.eclipticseasons.api.constant.tag.ClimateTypeBiomeTags;
import com.teamtea.eclipticseasons.common.core.SolarHolders;
import com.teamtea.eclipticseasons.common.core.biome.BiomeClimateManager;
import com.teamtea.eclipticseasons.common.core.solar.SolarDataManager;
import com.teamtea.eclipticseasons.config.CommonConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Tuple;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

import java.util.Optional;

public class EclipticSeasonsProvider implements SeasonProvider {

    /** Serene Seasons' tropical biome tag, so packs that fill it for the Serene Seasons API agree with this provider. */
    private static final TagKey<Biome> SERENE_TROPICAL_BIOMES = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("sereneseasons", "tropical_biomes"));

    private float seasonValue = 1.0f;

    @Override
    public Float getSeasonValue(Level level, BlockPos pos) {
        return seasonValue;
    }

    @Override
    public void updateTick(Level level, long dayTime) {
        Optional<SolarDataManager> solarDataManager = SolarHolders.getSaveDataLazy(level);
        solarDataManager.ifPresent(dataManager -> {
            // Ecliptic's day counter never wraps, but the season value must stay in [0, 4): 6 solar terms per season.
            int termDays = Math.max(1, CommonConfig.Season.lastingDaysOfEachTerm.get());
            int dayInYear = Math.floorMod(dataManager.getSolarTermsDay(), 24 * termDays);
            seasonValue = dayInYear / (6f * termDays);
        });
    }

    @Override
    public boolean shouldSnowMelt(Level level, BlockPos pos) {
        // Same rule as the Serene Seasons provider, with Ecliptic deciding whether it is cold enough to snow here.
        return CommonConfig.Temperature.iceMelt.get()
                && seasonValue < SeasonHelper.WINTER_START
                && EclipticSeasonsApi.getInstance().getPrecipitationAt(level, pos) != Biome.Precipitation.SNOW;
    }

    static boolean isTropical(Holder<Biome> biome) {
        if (biome.is(SERENE_TROPICAL_BIOMES)) {
            return true;
        }
        try {
            // Monsoonal is Ecliptic's wet/dry-season climate
            return BiomeClimateManager.getTag(biome.value()) == ClimateTypeBiomeTags.MONSOONAL;
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static void registerEclipticSeasonsProvider (){
        SeasonCompatibilityHandler.registerSeasonManager(EclipticSeasons.MODID, () -> {
            NormalSeasonManager seasonManager = new NormalSeasonManager(
                    // Use Ecliptic's own list of season dimensions instead of guessing from fixed time
                    world -> EclipticSeasonsApi.getInstance().isSeasonEnabled(world) ?
                            new Tuple<>(new EclipticSeasonsProvider(), new ActiveSeasonGrowthCalculator()) :
                            new Tuple<>(new NullSeasonProvider(), new NullSeasonGrowthCalculator())
            );
            seasonManager.setTropicalPredicate((world, pos) -> isTropical(world.getBiome(pos)));
            return seasonManager;
        });
    }
}
