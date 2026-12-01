package test;

import environment.*;
import environment.CitySimulationGUI.VisualVehicle;
import environment.FleetLifecycleManager.LifecycleOperationResult;
import jade.core.Profile;
import jade.core.ProfileImpl;
import jade.core.Runtime;
import jade.wrapper.AgentContainer;
import jade.wrapper.AgentController;
import metrics.TrafficMetricsCollector;

import javax.swing.*;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Suite de Testes Automatizados — Passo 2/3: Ajustes Funcionais das Ferramentas do Painel Lateral.
 *
 * Valida em ambiente real 3x3 com agentes JADE:
 * - Meteorologia automática, convergência/histerese do piso, modo manual explícito e Piso Auto
 * - Efeito físico real da meteorologia em velocidades e distâncias de segurança
 * - Contagens dinâmicas de veículos de emergência por categoria e distinção existência vs missão
 * - Seleção e desseleção por duplo clique (parado, em movimento, prioritário, zoom, espaço vazio, cruzamento)
 * - Remoção controlada do veículo selecionado (normal, ambulância, bombeiros, polícia, em missão/preempção)
 * - Encerramento limpo dos agentes JADE sem órfãos, libertação de cruzamentos e continuação estável da simulação
 * - Preservação da limpeza visual do Passo 1 e do limite atual de 50 veículos normais
 */
public class Passo2FunctionalToolsTestSuite {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("   TRAFFICMAS — SUITE DE TESTES DO PASSO 2/3 (FERRAMENTAS DO PAINEL LATERAL)");
        System.out.println("================================================================================");

        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(90_000L);
                System.err.println("[Watchdog] Timeout 90s atingido em Passo2FunctionalToolsTestSuite.");
                System.exit(2);
            } catch (InterruptedException ignored) {}
        }, "Passo2Test-Watchdog");
        watchdog.setDaemon(true);
        watchdog.start();

        AgentContainer container = null;
        try {
            container = bootstrap3x3Platform();

            test01_WeatherAutomaticWithoutAccidentalManual();
            test02_WeatherHysteresisConvergenceSimClock();
            test03_WeatherExplicitManualAndAutoRecovery();
            test04_WeatherPhysicalEffectsPreserved();
            test05_EmergencyCategoryCountsAndMissionDistinction();
            test06_DoubleClickSelectAndDeselectStationary();
            test07_DoubleClickMovingAndSwitchToPriority();
            test08_DoubleClickZoomEmptySpaceAndIntersection();
            test09_NoDanglingSelectionAfterRemoval();
            test10_RemoveSelectedNormalVehicleOverridesCombo();
            test11_RemoveSelectedAmbulanceInActiveMissionAndPreemption();
            test12_RemoveSelectedFireTruckReleasesYieldingCars();
            test13_RemoveSelectedPoliceDisablesEmptyEmergencyControls();
            test14_ZeroOrphanJadeAgentsAndOneToOneCorrespondence();
            test15_NoAutoReentryAndSimulationContinuesCleanly();
            test16_Passo1CleanupAndFleetLimitsPreserved();

        } catch (Throwable t) {
            failed++;
            System.err.println("[ERRO FATAL NA SUITE PASSO 2] " + t.getMessage());
            t.printStackTrace();
        } finally {
            SimulationClock.disableSimulatedMode();
            WeatherEnvironmentManager.getInstance().reset();
            if (CitySimulationGUI.peekInstance() != null) {
                CitySimulationGUI.peekInstance().shutdownGui();
            }
            if (container != null) {
                try {
                    container.kill();
                } catch (Throwable ignored) {}
            }
        }

        System.out.println("================================================================================");
        System.out.println("RESUMO PASSO 2: " + passed + " aprovados | " + failed + " falhados (Total: " + (passed + failed) + ")");
        System.out.println("================================================================================");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static AgentContainer bootstrap3x3Platform() throws Exception {
        SimulationClock.disableSimulatedMode();
        WeatherEnvironmentManager.getInstance().reset();
        NetworkTopologyConfig.activate3x3();
        TrafficMetricsCollector.reset(9);
        FleetLifecycleManager.getInstance().reset();
        IntersectionSafetyAuthority.resetAll();

        Runtime rt = Runtime.instance();
        Profile p = new ProfileImpl();
        p.setParameter(Profile.MAIN_PORT, "1499");
        p.setParameter(Profile.GUI, "false");
        AgentContainer container = rt.createMainContainer(p);

        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        fleet.bindContainer(container);
        TrafficEnvironment.getInstance();
        CitySimulationGUI gui = CitySimulationGUI.getInstance();

        AgentController central = container.createNewAgent(
                "AgenteCoordenadorCentral", "agents.CentralCoordinationAgent", new Object[] {});
        fleet.registerInfrastructureController("AgenteCoordenadorCentral", central);
        central.start();

        AgentController disruption = container.createNewAgent(
                "AgenteGestaoPerturbacoes", "agents.DisruptionManagementAgent", new Object[] {});
        fleet.registerInfrastructureController("AgenteGestaoPerturbacoes", disruption);
        disruption.start();

        for (int i = 0; i < 9; i++) {
            String cname = NetworkTopologyConfig.getActive().getIntersectionName(i);
            AgentController ns = container.createNewAgent(
                    "Semaforo_NS_" + cname, "agents.TrafficLightAgent", new Object[] { "Norte-Sul", i });
            AgentController ew = container.createNewAgent(
                    "Semaforo_EW_" + cname, "agents.TrafficLightAgent", new Object[] { "Este-Oeste", i });
            fleet.registerInfrastructureController("Semaforo_NS_" + cname, ns);
            fleet.registerInfrastructureController("Semaforo_EW_" + cname, ew);
            ns.start();
            ew.start();
        }

        fleet.initializeDefault3x3Fleet(container);
        awaitAgentCount(70, 6000);
        gui.refreshControlPanels();
        flushEdt();
        return container;
    }

    @SuppressWarnings("unchecked")
    private static void test01_WeatherAutomaticWithoutAccidentalManual() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        WeatherEnvironmentManager wem = WeatherEnvironmentManager.getInstance();
        wem.reset();
        gui.refreshWeatherControlState();
        flushEdt();

        JComboBox<WeatherType> cmbWeather = (JComboBox<WeatherType>) getField(gui, "cmbWeatherSelect");
        JComboBox<RoadCondition> cmbRoad = (JComboBox<RoadCondition>) getField(gui, "cmbRoadConditionSelect");
        JButton btnApply = (JButton) getField(gui, "btnWeatherApply");
        JLabel lblWeather = (JLabel) getField(gui, "lblWeatherStatus");

        // 1. CLEAR -> DRY [Auto]
        WeatherStateSnapshot sClear = wem.getSnapshot();
        boolean step1 = (sClear.getWeatherType() == WeatherType.CLEAR)
                && (sClear.getRoadCondition() == RoadCondition.DRY)
                && !sClear.isManualRoadOverride();

        // 2. Alterar apenas Céu para RAIN e clicar Aplicar (Piso NÃO tocado pelo utilizador)
        SwingUtilities.invokeAndWait(() -> {
            cmbWeather.setSelectedItem(WeatherType.RAIN);
            btnApply.doClick();
        });
        gui.awaitPendingGuiActions(2000);
        flushEdt();

        WeatherStateSnapshot sRain = wem.getSnapshot();
        final RoadCondition[] comboAfterRain = new RoadCondition[1];
        final String[] lblAfterRain = new String[1];
        SwingUtilities.invokeAndWait(() -> {
            comboAfterRain[0] = (RoadCondition) cmbRoad.getSelectedItem();
            lblAfterRain[0] = lblWeather.getText();
        });
        boolean step2 = (sRain.getWeatherType() == WeatherType.RAIN)
                && (sRain.getRoadCondition() == RoadCondition.WET)
                && !sRain.isManualRoadOverride()
                && (comboAfterRain[0] == RoadCondition.WET)
                && lblAfterRain[0].contains("[Auto]");

        // 3. Alterar apenas Céu para SNOW e clicar Aplicar
        SwingUtilities.invokeAndWait(() -> {
            cmbWeather.setSelectedItem(WeatherType.SNOW);
            btnApply.doClick();
        });
        gui.awaitPendingGuiActions(2000);
        flushEdt();

        WeatherStateSnapshot sSnow = wem.getSnapshot();
        final RoadCondition[] comboAfterSnow = new RoadCondition[1];
        SwingUtilities.invokeAndWait(() -> comboAfterSnow[0] = (RoadCondition) cmbRoad.getSelectedItem());
        boolean step3 = (sSnow.getWeatherType() == WeatherType.SNOW)
                && (sSnow.getRoadCondition() == RoadCondition.SNOW_COVERED)
                && !sSnow.isManualRoadOverride()
                && (comboAfterSnow[0] == RoadCondition.SNOW_COVERED);

        check("T01: Meteorologia automática (CLEAR->DRY, RAIN->WET, SNOW->SNOW_COVERED) sem modo manual acidental",
                step1 && step2 && step3,
                "step1=" + step1 + ", step2=" + step2 + " (road=" + sRain.getRoadCondition() + ", manual=" + sRain.isManualRoadOverride()
                        + "), step3=" + step3 + " (road=" + sSnow.getRoadCondition() + ", manual=" + sSnow.isManualRoadOverride() + ")");
    }

    @SuppressWarnings("unchecked")
    private static void test02_WeatherHysteresisConvergenceSimClock() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        WeatherEnvironmentManager wem = WeatherEnvironmentManager.getInstance();
        SimulationClock.enableSimulatedMode(100_000L);
        try {
            wem.reset();
            JComboBox<WeatherType> cmbWeather = (JComboBox<WeatherType>) getField(gui, "cmbWeatherSelect");
            JButton btnApply = (JButton) getField(gui, "btnWeatherApply");

            // RAIN -> CLEAR -> DRY após 10s simulados
            wem.setWeather(WeatherType.RAIN);
            gui.refreshWeatherControlState();
            flushEdt();

            SwingUtilities.invokeAndWait(() -> {
                cmbWeather.setSelectedItem(WeatherType.CLEAR);
                btnApply.doClick();
            });
            gui.awaitPendingGuiActions(2000);
            flushEdt();

            boolean wetImmediately = (wem.getSnapshot().getRoadCondition() == RoadCondition.WET)
                    && wem.isTransitionInProgress() && !wem.getSnapshot().isManualRoadOverride();

            SimulationClock.advanceSeconds(5.0);
            gui.stepSimulationOnce();
            boolean stillWetMidway = (wem.getSnapshot().getRoadCondition() == RoadCondition.WET);

            SimulationClock.advanceSeconds(6.0); // Total 11s > 10s drying
            gui.stepSimulationOnce();
            boolean dryAfterDrying = (wem.getSnapshot().getRoadCondition() == RoadCondition.DRY)
                    && !wem.isTransitionInProgress();

            // SNOW -> CLEAR -> WET (15s) -> DRY (+10s)
            wem.setWeather(WeatherType.SNOW);
            wem.setWeather(WeatherType.CLEAR);
            boolean snowStartsMelt = (wem.getSnapshot().getRoadCondition() == RoadCondition.SNOW_COVERED)
                    && (wem.getTransitionTargetRoad() == RoadCondition.WET);

            SimulationClock.advanceSeconds(16.0);
            gui.stepSimulationOnce();
            boolean meltedToWet = (wem.getSnapshot().getRoadCondition() == RoadCondition.WET)
                    && (wem.getTransitionTargetRoad() == RoadCondition.DRY);

            SimulationClock.advanceSeconds(11.0);
            gui.stepSimulationOnce();
            boolean driedToDry = (wem.getSnapshot().getRoadCondition() == RoadCondition.DRY)
                    && !wem.isTransitionInProgress();

            check("T02: Convergência temporal simulada (RAIN->CLEAR->DRY e SNOW->CLEAR->WET->DRY)",
                    wetImmediately && stillWetMidway && dryAfterDrying && snowStartsMelt && meltedToWet && driedToDry,
                    "rainWet=" + wetImmediately + ", mid=" + stillWetMidway + ", dry=" + dryAfterDrying
                            + ", snowMelt=" + snowStartsMelt + ", toWet=" + meltedToWet + ", toDry=" + driedToDry);
        } finally {
            SimulationClock.disableSimulatedMode();
            wem.reset();
            gui.refreshWeatherControlState();
            flushEdt();
        }
    }

    @SuppressWarnings("unchecked")
    private static void test03_WeatherExplicitManualAndAutoRecovery() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        WeatherEnvironmentManager wem = WeatherEnvironmentManager.getInstance();
        wem.reset();
        gui.refreshWeatherControlState();
        flushEdt();

        JComboBox<WeatherType> cmbWeather = (JComboBox<WeatherType>) getField(gui, "cmbWeatherSelect");
        JComboBox<RoadCondition> cmbRoad = (JComboBox<RoadCondition>) getField(gui, "cmbRoadConditionSelect");
        JButton btnApply = (JButton) getField(gui, "btnWeatherApply");
        JButton btnAuto = (JButton) getField(gui, "btnRoadAutoMode");
        JLabel lblWeather = (JLabel) getField(gui, "lblWeatherStatus");

        // Seleção manual explícita de ICY em céu limpo
        SwingUtilities.invokeAndWait(() -> {
            cmbRoad.setSelectedItem(RoadCondition.ICY);
            btnApply.doClick();
        });
        gui.awaitPendingGuiActions(2000);
        flushEdt();

        WeatherStateSnapshot sManual = wem.getSnapshot();
        final String[] txtManual = new String[1];
        SwingUtilities.invokeAndWait(() -> txtManual[0] = lblWeather.getText());
        boolean manualActivated = (sManual.getRoadCondition() == RoadCondition.ICY)
                && sManual.isManualRoadOverride()
                && txtManual[0].contains("[Manual]");

        // Mudar o céu para RAIN e clicar Piso Auto -> deve recuperar modo automático para WET
        SwingUtilities.invokeAndWait(() -> {
            cmbWeather.setSelectedItem(WeatherType.RAIN);
            btnApply.doClick();
        });
        gui.awaitPendingGuiActions(2000);
        boolean keptManualBeforeAuto = wem.getSnapshot().isManualRoadOverride()
                && wem.getSnapshot().getRoadCondition() == RoadCondition.ICY;

        SwingUtilities.invokeAndWait(btnAuto::doClick);
        gui.awaitPendingGuiActions(2000);
        flushEdt();

        WeatherStateSnapshot sRecovered = wem.getSnapshot();
        final String[] txtAuto = new String[1];
        SwingUtilities.invokeAndWait(() -> txtAuto[0] = lblWeather.getText());
        boolean autoRecovered = !sRecovered.isManualRoadOverride()
                && (sRecovered.getRoadCondition() == RoadCondition.WET)
                && txtAuto[0].contains("[Auto]");

        // Restaura CLEAR + DRY
        wem.reset();
        gui.refreshWeatherControlState();
        flushEdt();

        check("T03: Ativação manual explícita de piso (ICY [Manual]) e recuperação pelo botão Piso Auto",
                manualActivated && keptManualBeforeAuto && autoRecovered,
                "manual=" + manualActivated + ", kept=" + keptManualBeforeAuto + ", autoRecovered=" + autoRecovered);
    }

    private static void test04_WeatherPhysicalEffectsPreserved() {
        double muDry = RoadCondition.DRY.getFrictionCoefficient();
        double muWet = RoadCondition.WET.getFrictionCoefficient();
        double muSnow = RoadCondition.SNOW_COVERED.getFrictionCoefficient();
        double muIcy = RoadCondition.ICY.getFrictionCoefficient();

        double spdDry = RoadCondition.DRY.getSafeSpeedFactor();
        double spdWet = RoadCondition.WET.getSafeSpeedFactor();
        double spdSnow = RoadCondition.SNOW_COVERED.getSafeSpeedFactor();
        double spdIcy = RoadCondition.ICY.getSafeSpeedFactor();

        double distDry = RoadCondition.DRY.getSafeDistanceFactor();
        double distWet = RoadCondition.WET.getSafeDistanceFactor();
        double distSnow = RoadCondition.SNOW_COVERED.getSafeDistanceFactor();
        double distIcy = RoadCondition.ICY.getSafeDistanceFactor();

        boolean ok = (muDry == 1.00 && muWet == 0.70 && muSnow == 0.45 && muIcy == 0.25)
                && (spdDry > spdWet && spdWet > spdSnow && spdSnow > spdIcy)
                && (distDry < distWet && distWet < distSnow && distSnow < distIcy);

        check("T04: Parâmetros físicos da meteorologia preservados (velocidade decresce, distância segura cresce)",
                ok,
                "mu=[" + muDry + "," + muWet + "," + muSnow + "," + muIcy + "], dist=[" + distDry + "," + distWet + "," + distSnow + "," + distIcy + "]");
    }

    private static void test05_EmergencyCategoryCountsAndMissionDistinction() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        JLabel lblEmergency = (JLabel) getField(gui, "lblEmergencyStatus");

        int amb = fleet.getActiveAmbulanceCount();
        int fire = fleet.getActiveFireTruckCount();
        int pol = fleet.getActivePoliceCount();

        gui.refreshEmergencyControlState();
        flushEdt();
        final String[] htmlBefore = new String[1];
        SwingUtilities.invokeAndWait(() -> htmlBefore[0] = lblEmergency.getText());

        // Desativar missão da ambulância: continua a existir na frota (contagem continua 1), mas estado passa a INATIVA
        gui.setVehicleActiveMission("Ambulancia_INEM_01", false);
        gui.refreshEmergencyControlState();
        flushEdt();
        final String[] htmlInactive = new String[1];
        SwingUtilities.invokeAndWait(() -> htmlInactive[0] = lblEmergency.getText());
        int ambWhileInactive = fleet.getActiveAmbulanceCount();

        // Restaurar missão ativa
        gui.setVehicleActiveMission("Ambulancia_INEM_01", true);
        gui.refreshEmergencyControlState();
        flushEdt();

        boolean ok = (amb == 1 && fire == 1 && pol == 1)
                && htmlBefore[0].contains("Ambulâncias:</b> 1")
                && htmlBefore[0].contains("Bombeiros:</b> 1")
                && htmlBefore[0].contains("Polícia:</b> 1")
                && (ambWhileInactive == 1)
                && htmlInactive[0].contains("Ambulâncias:</b> 1")
                && htmlInactive[0].contains("INATIVA");

        check("T05: Contagens dinâmicas por categoria e distinção entre existência e missão inativa",
                ok,
                "counts=" + amb + "/" + fire + "/" + pol + ", ambWhileMissionInactive=" + ambWhileInactive);
    }

    private static void test06_DoubleClickSelectAndDeselectStationary() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        gui.clearVehicleSelection();
        gui.zoomReset();

        VisualVehicle target = gui.getVisualVehicle("Carro_01");
        if (target == null) {
            List<VisualVehicle> snap = gui.getVisualVehiclesSnapshot();
            for (VisualVehicle v : snap) {
                if (!v.isEmergency) {
                    target = v;
                    break;
                }
            }
        }
        target.currentSpeed = 0.0;
        int sx = (int) Math.round(target.x);
        int sy = (int) Math.round(target.y);

        // Clique simples (clickCount=1) NÃO deve selecionar o veículo
        gui.handleCanvasClick(sx, sy, 1);
        boolean singleClickDidNotSelect = (gui.getSelectedVehicleId() == null);

        // Primeiro duplo clique (clickCount=2) DEVE selecionar
        gui.handleCanvasClick(sx, sy, 2);
        boolean firstDoubleSelected = target.id.equals(gui.getSelectedVehicleId());

        // Segundo duplo clique no mesmo veículo DEVE desselecionar e limpar inspeção
        gui.handleCanvasClick(sx, sy, 2);
        flushEdt();
        boolean secondDoubleDeselected = (gui.getSelectedVehicleId() == null) && (gui.getSelectedVehicle() == null);

        JLabel lblInfo = (JLabel) getField(gui, "lblSelectedVehicleInfo");
        JButton btnDest = (JButton) getField(gui, "btnApplyDestination");
        final boolean[] uiReset = {false};
        SwingUtilities.invokeAndWait(() -> {
            uiReset[0] = lblInfo.getText().contains("Nenhum veículo selecionado") && !btnDest.isEnabled();
        });

        check("T06: Duplo clique seleciona e segundo duplo clique desseleciona veículo parado sem dados antigos",
                singleClickDidNotSelect && firstDoubleSelected && secondDoubleDeselected && uiReset[0],
                "singleNoSel=" + singleClickDidNotSelect + ", firstSel=" + firstDoubleSelected
                        + ", secondDesel=" + secondDoubleDeselected + ", uiReset=" + uiReset[0]);
    }

    private static void test07_DoubleClickMovingAndSwitchToPriority() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        gui.clearVehicleSelection();
        gui.zoomReset();

        // Avança alguns ticks para veículos estarem em movimento
        for (int i = 0; i < 8; i++) {
            gui.stepSimulationOnce();
        }
        VisualVehicle movingNormal = null;
        for (VisualVehicle v : gui.getVisualVehiclesSnapshot()) {
            if (!v.isEmergency && !v.offMapStandby) {
                movingNormal = v;
                break;
            }
        }
        VisualVehicle amb = gui.getVisualVehicle("Ambulancia_INEM_01");
        if (amb != null) {
            amb.offMapStandby = false;
        }

        gui.handleCanvasClick((int) Math.round(movingNormal.x), (int) Math.round(movingNormal.y), 2);
        boolean selNormal = movingNormal.id.equals(gui.getSelectedVehicleId());

        // Duplo clique noutro veículo (prioritário) troca diretamente a seleção
        gui.handleCanvasClick((int) Math.round(amb.x), (int) Math.round(amb.y), 2);
        boolean switchedToPriority = amb.id.equals(gui.getSelectedVehicleId());

        // Segundo duplo clique na viatura prioritária desseleciona
        gui.handleCanvasClick((int) Math.round(amb.x), (int) Math.round(amb.y), 2);
        boolean deselectedPriority = (gui.getSelectedVehicleId() == null);

        check("T07: Duplo clique em veículo em movimento e troca/desseleção em viatura prioritária",
                selNormal && switchedToPriority && deselectedPriority,
                "selNormal=" + selNormal + ", switched=" + switchedToPriority + ", desel=" + deselectedPriority);
    }

    private static void test08_DoubleClickZoomEmptySpaceAndIntersection() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        gui.clearVehicleSelection();

        VisualVehicle target = gui.getVisualVehicle("Carro_02");
        boolean zoom150Ok = false;
        boolean zoom065Ok = false;

        // Zoom 1.5x
        gui.setZoomScale(1.5);
        int sx15 = (int) Math.round(target.x * 1.5);
        int sy15 = (int) Math.round(target.y * 1.5);
        gui.handleCanvasClick(sx15, sy15, 2);
        zoom150Ok = target.id.equals(gui.getSelectedVehicleId());
        gui.handleCanvasClick(sx15, sy15, 2); // desseleciona
        zoom150Ok = zoom150Ok && (gui.getSelectedVehicleId() == null);

        // Zoom 0.65x
        gui.setZoomScale(0.65);
        int sx065 = (int) Math.round(target.x * 0.65);
        int sy065 = (int) Math.round(target.y * 0.65);
        gui.handleCanvasClick(sx065, sy065, 2);
        zoom065Ok = target.id.equals(gui.getSelectedVehicleId());
        gui.handleCanvasClick(sx065, sy065, 2); // desseleciona
        zoom065Ok = zoom065Ok && (gui.getSelectedVehicleId() == null);

        gui.zoomReset();

        // Duplo clique em espaço vazio (bloco central de edifício sem estrada: ex 20, 90)
        gui.handleCanvasClick(20, 90, 2);
        boolean emptySpaceSafe = (gui.getSelectedVehicleId() == null);

        // Clique simples num cruzamento (C5 = índice 4) seleciona o cruzamento
        int c5x = (int) Math.round(gui.getTopology().getIntersectionCenterX(4));
        int c5y = (int) Math.round(gui.getTopology().getIntersectionCenterY(4));
        gui.handleCanvasClick(c5x, c5y, 1);
        boolean crossingSelected = (gui.getSelectedIntersectionIndex() == 4);

        check("T08: Duplo clique com zoom (0.65x e 1.5x), espaço vazio e seleção de cruzamento por clique",
                zoom150Ok && zoom065Ok && emptySpaceSafe && crossingSelected,
                "z1.5=" + zoom150Ok + ", z0.65=" + zoom065Ok + ", empty=" + emptySpaceSafe + ", c5=" + crossingSelected);
    }

    private static void test09_NoDanglingSelectionAfterRemoval() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        gui.selectVehicle("Veiculo_Inexistente_999");
        boolean rejectedGhost = (gui.getSelectedVehicleId() == null);

        VisualVehicle car = gui.getVisualVehicle("Carro_47");
        gui.selectVehicle(car.id);
        boolean selectedBefore = car.id.equals(gui.getSelectedVehicleId());

        // Remover e tentar voltar a selecionar / inspecionar
        FleetLifecycleManager.getInstance().removeNormalVehicle(car.id);
        boolean clearedOnRemove = (gui.getSelectedVehicleId() == null);
        gui.selectVehicle(car.id);
        boolean cannotReselectRemoved = (gui.getSelectedVehicleId() == null);

        // Repõe o carro para manter 50 totais (47 normais + 3 prioritários) antes de T10
        FleetLifecycleManager.getInstance().addNormalVehicle();
        awaitAgentCount(70, 3000);

        check("T09: Impossibilidade de seleção associada a veículo inexistente ou já removido",
                rejectedGhost && selectedBefore && clearedOnRemove && cannotReselectRemoved,
                "ghost=" + rejectedGhost + ", cleared=" + clearedOnRemove + ", noResel=" + cannotReselectRemoved);
    }

    private static void test10_RemoveSelectedNormalVehicleOverridesCombo() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();

        String targetId = "Carro_03";
        gui.selectVehicle(targetId);

        // Garantir que comboRemoveTarget está em "Último Normal" (não em Carro_03)
        JComboBox<?> combo = (JComboBox<?>) getField(gui, "comboRemoveTarget");
        SwingUtilities.invokeAndWait(() -> combo.setSelectedIndex(0));

        // Clicar no botão real "- Remover Veículo"
        SwingUtilities.invokeAndWait(() -> gui.getBtnRemoveVehicle().doClick());
        gui.awaitPendingGuiActions(3000);
        awaitAgentGone(targetId, 3000);
        flushEdt();

        boolean removedSelected = !fleet.isNormalVehicle(targetId)
                && (gui.getVisualVehicle(targetId) == null)
                && (fleet.getActiveNormalVehicleCount() == 46)
                && (gui.getSelectedVehicleId() == null)
                && !fleet.isJadeAgentAliveInContainer(targetId);

        check("T10: Remoção de veículo normal selecionado no mapa tem precedência sobre 'Último Normal'",
                removedSelected,
                "removedId=" + targetId + ", normais=" + fleet.getActiveNormalVehicleCount()
                        + ", aliveInContainer=" + fleet.isJadeAgentAliveInContainer(targetId));
    }

    private static void test11_RemoveSelectedAmbulanceInActiveMissionAndPreemption() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        String ambId = "Ambulancia_INEM_01";

        // Coloca a ambulância em missão ativa e com preempção ativa em C5 (índice 4)
        gui.setVehicleActiveMission(ambId, true);
        IntersectionSafetyAuthority authC5 = IntersectionSafetyAuthority.getAuthority(4);
        authC5.requestEmergency(ambId, 0, null);
        boolean preemptionActiveBefore = authC5.isEmergencyActive();

        // Seleciona a ambulância no mapa e remove pelo botão "- Remover Veículo"
        gui.selectVehicle(ambId);
        SwingUtilities.invokeAndWait(() -> gui.getBtnRemoveVehicle().doClick());
        gui.awaitPendingGuiActions(3000);
        awaitAgentGone(ambId, 3000);
        flushEdt();

        JLabel lblEmergency = (JLabel) getField(gui, "lblEmergencyStatus");
        JComboBox<?> cmbEmergency = (JComboBox<?>) getField(gui, "cmbEmergencySelect");
        final String[] emergText = new String[1];
        final boolean[] inCombo = {false};
        SwingUtilities.invokeAndWait(() -> {
            emergText[0] = lblEmergency.getText();
            for (int i = 0; i < cmbEmergency.getItemCount(); i++) {
                if (ambId.equals(cmbEmergency.getItemAt(i))) inCombo[0] = true;
            }
        });

        boolean ok = preemptionActiveBefore
                && !authC5.isEmergencyActive()
                && !fleet.isPriorityVehicle(ambId)
                && (fleet.getActiveAmbulanceCount() == 0)
                && (fleet.getActivePriorityVehicleCount() == 2)
                && (gui.getVisualVehicle(ambId) == null)
                && (gui.getSelectedVehicleId() == null)
                && !VehicleControlGateway.getInstance().isAgentRegistered(ambId)
                && !fleet.isJadeAgentAliveInContainer(ambId)
                && emergText[0].contains("Ambulâncias:</b> 0")
                && !emergText[0].contains("Ambulância INEM")
                && !inCombo[0];

        check("T11: Remoção de Ambulância selecionada em missão/preempção encerra agente, liberta C5 e atualiza UI",
                ok,
                "preemptCleared=" + (!authC5.isEmergencyActive()) + ", ambCount=" + fleet.getActiveAmbulanceCount()
                        + ", inCombo=" + inCombo[0] + ", alive=" + fleet.isJadeAgentAliveInContainer(ambId));
    }

    private static void test12_RemoveSelectedFireTruckReleasesYieldingCars() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        String fireId = "Bombeiros_Sapadores_01";

        // Simula um veículo normal a ceder passagem aos Bombeiros
        VisualVehicle yieldingCar = null;
        for (VisualVehicle v : gui.getVisualVehiclesSnapshot()) {
            if (!v.isEmergency) {
                yieldingCar = v;
                v.yieldingToEmergencyId = fireId;
                v.yieldState = VehicleYieldState.YIELDING_RIGHT;
                break;
            }
        }

        gui.selectVehicle(fireId);
        LifecycleOperationResult res = gui.performInteractiveRemoveSelectedVehicle(null);
        awaitAgentGone(fireId, 3000);
        flushEdt();

        boolean releasedYield = (yieldingCar != null)
                && (yieldingCar.yieldingToEmergencyId == null)
                && (yieldingCar.yieldState == VehicleYieldState.RESUMING_ROUTE || yieldingCar.yieldState == VehicleYieldState.NORMAL_DRIVING);

        boolean ok = res.success
                && fireId.equals(res.vehicleId)
                && (fleet.getActiveFireTruckCount() == 0)
                && (fleet.getActivePriorityVehicleCount() == 1)
                && !fleet.isJadeAgentAliveInContainer(fireId)
                && releasedYield;

        check("T12: Remoção de Bombeiros selecionados encerra agente JADE, zera contagem e liberta cedências",
                ok,
                "fireCount=" + fleet.getActiveFireTruckCount() + ", releasedYield=" + releasedYield
                        + ", alive=" + fleet.isJadeAgentAliveInContainer(fireId));
    }

    private static void test13_RemoveSelectedPoliceDisablesEmptyEmergencyControls() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        String polId = "Viatura_Policia_01";

        gui.selectVehicle(polId);
        LifecycleOperationResult res = gui.performInteractiveRemoveSelectedVehicle(null);
        awaitAgentGone(polId, 3000);
        flushEdt();

        JLabel lblEmergency = (JLabel) getField(gui, "lblEmergencyStatus");
        JComboBox<?> cmbEmergency = (JComboBox<?>) getField(gui, "cmbEmergencySelect");
        JButton btnUrgUp = (JButton) getField(gui, "btnEmergencyUrgUp");
        JButton btnMission = (JButton) getField(gui, "btnEmergencyToggleMission");

        final boolean[] uiEmptyOk = {false};
        SwingUtilities.invokeAndWait(() -> {
            String txt = lblEmergency.getText();
            uiEmptyOk[0] = txt.contains("Ambulâncias:</b> 0")
                    && txt.contains("Bombeiros:</b> 0")
                    && txt.contains("Polícia:</b> 0")
                    && txt.contains("Nenhuma viatura prioritária")
                    && (cmbEmergency.getItemCount() == 0)
                    && !btnUrgUp.isEnabled()
                    && !btnMission.isEnabled();
        });

        boolean ok = res.success
                && polId.equals(res.vehicleId)
                && (fleet.getActivePoliceCount() == 0)
                && (fleet.getActivePriorityVehicleCount() == 0)
                && !fleet.isJadeAgentAliveInContainer(polId)
                && uiEmptyOk[0];

        check("T13: Remoção de Polícia selecionada zera contagens e desativa controlos quando frota prioritária vazia",
                ok,
                "polCount=" + fleet.getActivePoliceCount() + ", uiEmptyOk=" + uiEmptyOk[0]);
    }

    private static void test14_ZeroOrphanJadeAgentsAndOneToOneCorrespondence() {
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        // Esperados: 46 normais + 0 prioritários + 18 semáforos + 2 centrais = 66 agentes JADE
        awaitAgentCount(66, 3000);
        int liveTotal = fleet.getLiveJadeAgentsCount();
        int liveEmerg = fleet.getLiveJadeAgentsCountByType("EmergencyVehicleAgent");
        int liveNorm = fleet.getLiveJadeAgentsCountByType("VehicleAgent");
        boolean oneToOne = fleet.verifyOneToOneCorrespondence();

        boolean noOrphans = !fleet.isJadeAgentAliveInContainer("Ambulancia_INEM_01")
                && !fleet.isJadeAgentAliveInContainer("Bombeiros_Sapadores_01")
                && !fleet.isJadeAgentAliveInContainer("Viatura_Policia_01")
                && !fleet.isJadeAgentAliveInContainer("Carro_03");

        boolean ok = (liveTotal == 66) && (liveEmerg == 0) && (liveNorm == 46) && oneToOne && noOrphans;

        check("T14: Ausência total de agentes JADE órfãos e correspondência estrita 1:1 mantida",
                ok,
                "liveTotal=" + liveTotal + ", liveNorm=" + liveNorm + ", liveEmerg=" + liveEmerg
                        + ", 1:1=" + oneToOne + ", noOrphans=" + noOrphans);
    }

    private static void test15_NoAutoReentryAndSimulationContinuesCleanly() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();

        // Executa 60 ticks (~2s simulados) para confirmar continuação normal sem reentrada das viaturas removidas
        boolean safetyOk = true;
        for (int t = 0; t < 60; t++) {
            gui.stepSimulationOnce();
            for (int i = 0; i < 9; i++) {
                IntersectionSafetyAuthority auth = IntersectionSafetyAuthority.getAuthority(i);
                if (auth.getLightState(0) == CitySimulationGUI.LightState.GREEN
                        && auth.getLightState(1) == CitySimulationGUI.LightState.GREEN) {
                    safetyOk = false;
                }
            }
        }

        boolean noReentry = (gui.getVisualVehicle("Ambulancia_INEM_01") == null)
                && (gui.getVisualVehicle("Bombeiros_Sapadores_01") == null)
                && (gui.getVisualVehicle("Viatura_Policia_01") == null)
                && (gui.getVisualVehicle("Carro_03") == null)
                && (fleet.getActivePriorityVehicleCount() == 0)
                && (fleet.getActiveNormalVehicleCount() == 46);

        check("T15: Sem reentrada automática das viaturas removidas e simulação continua estável e segura",
                safetyOk && noReentry,
                "safetyOk=" + safetyOk + ", noReentry=" + noReentry);
    }

    private static void test16_Passo1CleanupAndFleetLimitsPreserved() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        JLabel lblWeather = (JLabel) getField(gui, "lblWeatherStatus");
        JLabel lblEmergency = (JLabel) getField(gui, "lblEmergencyStatus");

        final boolean[] passo1Intact = {false};
        SwingUtilities.invokeAndWait(() -> {
            String w = lblWeather.getText();
            String e = lblEmergency.getText();
            passo1Intact[0] = !w.contains("Atrito") && !w.contains("Vel. Segura") && !w.contains("Dist. Segura")
                    && !e.contains("Cedências Físicas");
        });

        boolean limitIntact = (fleet.getMaxTotalVehicles() == 50);

        check("T16: Preservação integral da limpeza visual do Passo 1 e do limite global de 50 veículos",
                passo1Intact[0] && limitIntact,
                "passo1Intact=" + passo1Intact[0] + ", maxTotal=" + fleet.getMaxTotalVehicles());
    }

    private static void awaitAgentCount(int expected, long timeoutMs) {
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && fleet.getLiveJadeAgentsCount() != expected) {
            try { Thread.sleep(30); } catch (InterruptedException ignored) {}
        }
    }

    private static void awaitAgentGone(String localName, long timeoutMs) {
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline && fleet.isJadeAgentAliveInContainer(localName)) {
            try { Thread.sleep(30); } catch (InterruptedException ignored) {}
        }
    }

    private static void flushEdt() throws Exception {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeAndWait(() -> {});
        }
    }

    private static Object getField(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void check(String name, boolean ok, String details) {
        if (ok) {
            passed++;
            System.out.println("[PASSOU] " + name + " (" + details + ")");
        } else {
            failed++;
            System.out.println("[FALHOU] " + name + " (" + details + ")");
        }
    }
}
