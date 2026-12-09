package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ForcedViaInserter;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.ViaInfo;
import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Unit tests for Phase 2 settings: via_to_smd_pad_min_gap and layer_trace_costs. */
class Phase2SettingsTest {

  private static final String SMD_AND_TH_DSN =
      """
      (pcb phase2gap (resolution um 1) (unit um)
        (structure (layer top (type signal)) (layer bottom (type signal))
          (boundary (rect pcb 0 0 8000 5000)) (via V) (rule (width 150) (clearance 150)))
        (placement
          (component CSMD (place U1 2000 2000 front 0))
          (component CTH (place J1 5000 2000 front 0)))
        (library
          (image CSMD (pin PSMD 1 0 0))
          (image CTH (pin PTH 1 0 0))
          (padstack PSMD (shape (rect top -200 -200 200 200)) (attach off))
          (padstack PTH (shape (circle top 800)) (shape (circle bottom 800)) (attach off))
          (padstack V (shape (circle top 600)) (shape (circle bottom 600)) (attach off)))
        (network (net N1 (pins U1-1 J1-1))))
      """;

  private static RoutingBoard createTwoLayerBoard() {
    Layer layer1 = new Layer("Top", true);
    Layer layer2 = new Layer("Bottom", true);
    LayerStructure layerStructure = new LayerStructure(new Layer[] {layer1, layer2});
    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(layerStructure, 10);
    BoardRules boardRules = new BoardRules(layerStructure, clearanceMatrix);
    boardRules.createDefaultNetClass();
    return new RoutingBoard(
        new IntBox(0, 0, 2_000_000, 1_000_000),
        layerStructure,
        new PolylineShape[] {TileShape.getInstance(0, 0, 2_000_000, 1_000_000)},
        0,
        boardRules,
        new Communication());
  }

  private static RoutingBoard readBoard(String dsn) {
    ByteArrayInputStream stream = new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8));
    BoardReadResult result = DsnReader.readBoard(stream, null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  @Test
  void cliParsesAndMergesViaToSmdPadMinGapAndLayerTraceCosts() {
    CliSettings cli =
        new CliSettings(
            new String[] {
              "--router.autorouter.via_to_smd_pad_min_gap=10",
              "--router.scoring.layer_trace_costs=1.0,2.5"
            });

    RouterSettings merged = new SettingsMerger(new DefaultSettings(), cli).merge();
    assertNotNull(merged.autorouter.viaToSmdPadMinGap);
    assertEquals(10.0, merged.autorouter.viaToSmdPadMinGap, 1e-9);
    assertArrayEquals(new double[] {1.0, 2.5}, merged.scoring.layerTraceCosts, 1e-9);
  }

  @Test
  void cloneDeepCopiesPhase2Fields() {
    RouterSettings original = new DefaultSettings().getSettings();
    original.autorouter.viaToSmdPadMinGap = 12.5;
    original.scoring.layerTraceCosts = new double[] {1.0, 3.0};

    RouterSettings copy = original.clone();
    assertEquals(12.5, copy.autorouter.viaToSmdPadMinGap, 1e-9);
    assertArrayEquals(new double[] {1.0, 3.0}, copy.scoring.layerTraceCosts, 1e-9);

    original.scoring.layerTraceCosts[1] = 9.0;
    assertEquals(3.0, copy.scoring.layerTraceCosts[1], 1e-9);
  }

  @Test
  void boardRulesClampsViaToSmdPadMinGap() {
    RoutingBoard board = createTwoLayerBoard();
    assertEquals(0, board.rules.getViaToSmdPadMinGap());

    board.rules.setViaToSmdPadMinGap(254);
    assertEquals(254, board.rules.getViaToSmdPadMinGap());

    board.rules.setViaToSmdPadMinGap(-50);
    assertEquals(0, board.rules.getViaToSmdPadMinGap());
  }

  @Test
  void layerTraceCostsScalesBothDirectionsAndIsIdempotent() {
    RoutingBoard board = createTwoLayerBoard();

    RouterSettings baseline = new DefaultSettings().getSettings();
    baseline.applyBoardSpecificOptimizations(board);

    RouterSettings scaled = new DefaultSettings().getSettings();
    scaled.scoring.layerTraceCosts = new double[] {1.0, 2.5};
    scaled.applyBoardSpecificOptimizations(board);

    assertEquals(
        baseline.getPreferredDirectionTraceCosts(0),
        scaled.getPreferredDirectionTraceCosts(0),
        1e-9);
    assertEquals(
        baseline.getAgainstPreferredDirectionTraceCosts(0),
        scaled.getAgainstPreferredDirectionTraceCosts(0),
        1e-9);
    assertEquals(
        baseline.getPreferredDirectionTraceCosts(1) * 2.5,
        scaled.getPreferredDirectionTraceCosts(1),
        1e-9);
    assertEquals(
        baseline.getAgainstPreferredDirectionTraceCosts(1) * 2.5,
        scaled.getAgainstPreferredDirectionTraceCosts(1),
        1e-9);

    double layer1Pref = scaled.getPreferredDirectionTraceCosts(1);
    double layer1Against = scaled.getAgainstPreferredDirectionTraceCosts(1);
    scaled.applyBoardSpecificOptimizations(board);
    assertEquals(layer1Pref, scaled.getPreferredDirectionTraceCosts(1), 1e-9);
    assertEquals(layer1Against, scaled.getAgainstPreferredDirectionTraceCosts(1), 1e-9);
  }

  @Test
  void clearOfSmdPadsEnforcesGapAndIgnoresThroughHolePads() {
    RoutingBoard board = readBoard(SMD_AND_TH_DSN);
    ViaInfo viaInfo = board.rules.viaInfos.get(0);

    // SMD pad center=(2000,2000) half-width=200 (right edge=2200), via radius=300.
    // Center at x=2600 -> edge-to-edge gap = 2600 - 2200 - 300 = 100 um.
    // Center at x=2800 -> edge-to-edge gap = 2800 - 2200 - 300 = 300 um.
    IntPoint tooCloseToSmd = new IntPoint(2600, 2000);
    IntPoint clearOfSmd = new IntPoint(2800, 2000);
    // Through-hole pad center=(5000,2000) radius=400, via radius=300.
    // Center at x=5800 -> edge-to-edge gap = 5800 - 5400 - 300 = 100 um (must not be blocked).
    IntPoint nearThroughHole = new IntPoint(5800, 2000);

    // Disabled by default (0): all locations pass clearOfSmdPads.
    assertTrue(ForcedViaInserter.clearOfSmdPads(board, viaInfo.getPadstack(), tooCloseToSmd));

    // Enforce 254 um (~10 mil) minimum edge gap to SMD pads.
    board.rules.setViaToSmdPadMinGap(254);
    assertFalse(ForcedViaInserter.clearOfSmdPads(board, viaInfo.getPadstack(), tooCloseToSmd));
    assertTrue(ForcedViaInserter.clearOfSmdPads(board, viaInfo.getPadstack(), clearOfSmd));
    assertTrue(ForcedViaInserter.clearOfSmdPads(board, viaInfo.getPadstack(), nearThroughHole));
  }
}
