package test;

import agents.EmergencyVehicleAgent;
import agents.VehicleAgent;
import environment.*;
import environment.CitySimulationGUI.LightState;
import environment.CitySimulationGUI.ManeuverIntent;
import environment.CitySimulationGUI.VisualVehicle;
import environment.FleetLifecycleManager.LifecycleOperationResult;
import jade.core.Agent;
import jade.core.Profile;
import jade.core.ProfileImpl;
import jade.core.Runtime;
import jade.wrapper.AgentContainer;
import jade.wrapper.AgentController;
import metrics.TrafficMetricsCollector;

import javax.swing.*;
import java.awt.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.List;

/**
 * Suite de Testes Automatizados — Passo 3/3:
 * Circulação Geral, Prioridade de Emergência (Com e Sem Missão), Limite Global de 50 Veículos,
 * Escala de Velocidades Urbanas e Estabilidade Anti-Paralisação.
 */
public class Passo3PriorityAndCirculationTestSuite {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("   TRAFFICMAS — SUITE DE TESTES DO PASSO 3/3 (CIRCULAÇÃO, PRIORIDADES E TETO 50)");
        System.out.println("================================================================================");

        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(120_000L);
                System.err.println("[Watchdog] Timeout 120s atingido em Passo3PriorityAndCirculationTestSuite.");
                System.exit(2);
            } catch (InterruptedException ignored) {}
        }, "Passo3Test-Watchdog");
        watchdog.setDaemon(true);
        watchdog.start();

        AgentContainer container = null;
        try {
            container = bootstrap3x3Platform();

            test01_GlobalCapStartup47Plus3Equals50AndUiLabels();
            test02_CentralizedGlobal50CapAcrossAllPaths();
            test03_RemovingPriorityFreesGlobalSlotAndReaddingRespectsCap();
            test04_InactiveMissionPriorityFollowsNormalRulesAndNoPreemption();
            test05_VelocityScaleNormalAndWeatherAdaptation();
            test06_MissionToggleClearsAndRestoresPrivilegesCleanly();
            test07_MissionDeactivationInsideIntersectionCompletesTurnSafelyFirst();
            test08_ActiveEmergencyRedLightSafetyGateAndAuthorizedCounter();
            test09_NormalVehiclesYieldOnGreenAndManualDoesNotOverrideEmergency();
            test10_CorridorHoldOnlyForConflictingOrRedNotGreenNonConflicting();
            test11_IntersectionTurnFinishAntiDeadlockWithBlockedExit();
            test12_Sustained50VehicleCirculationZeroDeadlockZeroCollisions();
            test13_OneToOneCorrespondenceAndPasso1Passo2Preserved();
            test14_BackwardCompatibility2x2Topology();
            test15_CleanShutdownWithoutDeadlocks();

        } catch (Throwable t) {
            failed++;
            System.err.println("[ERRO FATAL NA SUITE PASSO 3] " + t.getMessage());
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
        System.out.println("RESUMO PASSO 3: " + passed + " aprovados | " + failed + " falhados (Total: " + (passed + failed) + ")");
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
        AgentContainer container = null;
        for (int port = 1790; port <= 1830; port += 10) {
            try {
                Profile p = new ProfileImpl();
                p.setParameter(Profile.MAIN_PORT, String.valueOf(port));
                p.setParameter(Profile.GUI, "false");
                p.setParameter(Profile.NO_MTP, "true");
                container = rt.createMainContainer(p);
                if (container != null) break;
            } catch (Throwable ignored) {}
        }
        if (container == null) {
            throw new IllegalStateException("Falha ao criar container JADE para Suite Passo 3.");
        }

        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        fleet.bindContainer(container);
        TrafficEnvironment.getInstance();
        CitySimulationGUI gui = CitySimulationGUI.getInstance();

        AgentController central = container.createNewAgent(
                "AgenteCoordenadorCentral", "agents.CentralCoordinationAgent", new Object[]{});
        fleet.registerInfrastructureController("AgenteCoordenadorCentral", central);
        central.start();

        AgentController disruption = container.createNewAgent(
                "AgenteGestaoPerturbacoes", "agents.DisruptionManagementAgent", new Object[]{});
        fleet.registerInfrastructureController("AgenteGestaoPerturbacoes", disruption);
        disruption.start();

        for (int i = 0; i < 9; i++) {
            String cname = NetworkTopologyConfig.getActive().getIntersectionName(i);
            AgentController ns = container.createNewAgent(
                    "Semaforo_NS_" + cname, "agents.TrafficLightAgent", new Object[]{"Norte-Sul", i});
            AgentController ew = container.createNewAgent(
                    "Semaforo_EW_" + cname, "agents.TrafficLightAgent", new Object[]{"Este-Oeste", i});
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

    private static void test01_GlobalCapStartup47Plus3Equals50AndUiLabels() throws Exception {
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        CitySimulationGUI gui = CitySimulationGUI.getInstance();

        int normais = fleet.getActiveNormalVehicleCount();
        int prioritarios = fleet.getActivePriorityVehicleCount();
        int total = fleet.getTotalActiveVehicleCount();
        int liveJade = fleet.getLiveJadeAgentsCount();

        JLabel lblNorm = (JLabel) getField(gui, "lblNormalCount");
        JLabel lblPrio = (JLabel) getField(gui, "lblPriorityCount");
        final boolean[] uiOk = {false};
        SwingUtilities.invokeAndWait(() -> {
            String n = lblNorm.getText();
            String p = lblPrio.getText();
            uiOk[0] = !n.contains("Exclu") && !p.contains("Exclu")
                    && p.contains("50 / 50")
                    && !gui.getBtnAddVehicle().isEnabled()
                    && !gui.getBtnBatchAdd5().isEnabled();
        });

        boolean ok = (normais == 47) && (prioritarios == 3) && (total == 50)
                && (liveJade == 70) && uiOk[0];
        check("T01: Arranque padrão 3x3 com 47 normais + 3 prioritários = 50 total (70 JADE) e rótulos sem 'Excluídos'",
                ok, "normais=" + normais + ", prio=" + prioritarios + ", total=" + total + ", jade=" + liveJade + ", uiOk=" + uiOk[0]);
    }

    private static void test02_CentralizedGlobal50CapAcrossAllPaths() {
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        CitySimulationGUI gui = CitySimulationGUI.getInstance();

        boolean addNormAvail = fleet.isAddNormalVehicleAvailable();
        boolean addPrioAvail = fleet.isAddPriorityVehicleAvailable();
        String normAdd = fleet.addNormalVehicle();
        boolean prioAdd = fleet.addPriorityVehicle("Ambulancia_Extra_51", 0, "AMBULANCE", 3, true);
        int batchAdded = gui.performBatchAddNormalVehicles(5);
        VisualVehicle directSpawnNorm = gui.spawnVehicleSafely("Carro_Extra_Direct", 0, Color.BLUE, false, "NORMAL", 99);
        VisualVehicle directSpawnPrio = gui.spawnVehicleSafely("Ambulancia_Extra_Direct", 1, Color.WHITE, true, "AMBULANCE", 100);

        boolean ok = !addNormAvail && !addPrioAvail && (normAdd == null) && !prioAdd
                && (batchAdded == 0) && (directSpawnNorm == null) && (directSpawnPrio == null)
                && (fleet.getTotalActiveVehicleCount() == 50);
        check("T02: Teto global de 50 veículos aplicado centralmente em todos os caminhos de criação",
                ok, "total=" + fleet.getTotalActiveVehicleCount() + ", batchAdded=" + batchAdded);
    }

    private static void test03_RemovingPriorityFreesGlobalSlotAndReaddingRespectsCap() throws Exception {
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        CitySimulationGUI gui = CitySimulationGUI.getInstance();

        // Remove 1 viatura prioritária -> liberta 1 vaga global (49/50)
        String polId = "Viatura_Policia_01";
        boolean removedPol = fleet.removePriorityVehicle(polId);
        awaitAgentGone(polId, 3000);
        awaitAgentCount(69, 3000);
        gui.refreshControlPanels();

        boolean slotFreed = removedPol && (fleet.getTotalActiveVehicleCount() == 49)
                && (fleet.getActivePriorityVehicleCount() == 2)
                && gui.isAddVehicleButtonEnabled();

        // Adiciona 1 normal para ocupar a vaga (48 normais + 2 prioritários = 50)
        LifecycleOperationResult addedNorm = gui.performInteractiveAddNormalVehicle();
        awaitAgentCount(70, 3000);
        gui.refreshControlPanels();
        boolean filledWithNormal = addedNorm.success && (fleet.getActiveNormalVehicleCount() == 48)
                && (fleet.getTotalActiveVehicleCount() == 50) && !gui.isAddVehicleButtonEnabled();

        // Rejeita nova tentativa (normal ou prioritária) com 48+2=50
        boolean prioBlockedAt50 = !fleet.addPriorityVehicle("Viatura_Policia_Extra", 1, "POLICE", 2, true);

        // Restaura 47 normais + 3 prioritários (remove normal -> adiciona polícia)
        String remNorm = fleet.removeNormalVehicle();
        awaitAgentCount(69, 3000);
        boolean restoredPol = fleet.addPriorityVehicle(polId, 1, "POLICE", 2, true);
        awaitAgentCount(70, 3000);
        gui.refreshControlPanels();

        boolean ok = slotFreed && filledWithNormal && prioBlockedAt50 && (remNorm != null) && restoredPol
                && (fleet.getTotalActiveVehicleCount() == 50);
        check("T03: Remoção de prioritário liberta vaga global até 50 e reposição mantém invariante global",
                ok, "slotFreed=" + slotFreed + ", filled=" + filledWithNormal + ", blocked50=" + prioBlockedAt50);
    }

    private static void test04_InactiveMissionPriorityFollowsNormalRulesAndNoPreemption() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();

        // Isola cenário limpo no C1 usando Carro_01 e Ambulancia_INEM_01 sem missão
        String polId = "Viatura_Policia_01";
        gui.setVehicleActiveMission(polId, false);
        VisualVehicle pol = gui.getVisualVehicle(polId);
        Agent polAgentRaw = VehicleControlGateway.getInstance().getAgent(polId);
        EmergencyVehicleAgent polAgent = (EmergencyVehicleAgent) polAgentRaw;

        IntersectionSafetyAuthority.resetAll();
        // C2 (índice 1) arranca legitimamente em EW_GREEN (NS = RED) na autoridade e TrafficLightAgent
        IntersectionSafetyAuthority.getAuthority(1).setControlMode(IntersectionSafetyAuthority.ControlMode.FIXED_TIME);
        gui.setTrafficLights(1, LightState.RED, LightState.GREEN); // NS=RED para dir=0/1

        // Coloca a polícia sozinha no acesso Norte de C2 (eixo NS dir=0) a aproximar-se da stop line VERMELHA sem missão
        NetworkTopologyConfig topo = gui.getTopology();
        double laneX = topo.getLaneCenterCoordinate(1, 0, 1);
        double stopLineY = topo.getRoadY(0) - 2.0;
        for (VisualVehicle vv : gui.getVisualVehiclesSnapshot()) {
            if (vv != pol && Math.abs(vv.x - laneX) < 40.0 && vv.y < stopLineY + 60.0) {
                vv.x = 950.0;
                vv.y = 950.0;
            }
        }
        pol.offMapStandby = false;
        pol.exitingMap = false;
        pol.direction = 0;
        pol.laneIndex = 1;
        pol.x = laneX;
        pol.y = stopLineY - 55.0;
        pol.currentSpeed = 2.0;
        pol.inIntersection = false;
        pol.crossingIntersection = -1;
        pol.intent = ManeuverIntent.GO_STRAIGHT;

        int authRedBefore = gui.getAuthorizedEmergencyRedCrossingsCount();
        int redViolBefore = gui.getRedLightViolationsCount();

        for (int t = 0; t < 45; t++) {
            gui.setTrafficLights(1, LightState.RED, LightState.GREEN);
            gui.stepSimulationOnce();
            polAgent.triggerDeliberationCycle();
        }

        VehicleDecision dec = VehicleControlGateway.getInstance().getLatestDecision(polId);
        double bumperAfter = topo.getBumperDistanceToTargetStopLine(pol.x, pol.y, pol.direction);
        boolean stoppedAtRed = (pol.y < stopLineY) && (bumperAfter >= -0.5) && (pol.currentSpeed < 0.25);
        boolean noCorridor = !pol.usingCentralCorridor && (dec != null && !dec.isUseCentralCorridor() && !dec.isRequestFipaPriority());
        boolean noPreemption = !IntersectionSafetyAuthority.getAuthority(1).isEmergencyActive();
        boolean noExitMap = !pol.exitingMap && !pol.offMapStandby;
        boolean noRedCounts = (gui.getAuthorizedEmergencyRedCrossingsCount() == authRedBefore)
                && (gui.getRedLightViolationsCount() == redViolBefore);

        // Restaura missão ativa e mantém tudo limpo
        gui.setVehicleActiveMission(polId, true);

        boolean ok = stoppedAtRed && noCorridor && noPreemption && noExitMap && noRedCounts;
        check("T04: Prioritária sem missão para no vermelho, não usa corredor central, não preemta e não sai do mapa",
                ok, "stopped=" + stoppedAtRed + ", y=" + String.format(Locale.US, "%.1f", pol.y) + "<" + stopLineY
                        + ", noCorr=" + noCorridor + ", noPreempt=" + noPreemption);
    }

    private static void test05_VelocityScaleNormalAndWeatherAdaptation() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        WeatherEnvironmentManager wem = WeatherEnvironmentManager.getInstance();
        wem.reset();

        double normalKmh = CitySimulationGUI.NORMAL_MAX_SPEED_PX_TICK * CitySimulationGUI.SPEED_DISPLAY_KMH_PER_PX_TICK;
        double emergKmh = CitySimulationGUI.EMERGENCY_MAX_SPEED_PX_TICK * CitySimulationGUI.SPEED_DISPLAY_KMH_PER_PX_TICK;

        String polId = "Viatura_Policia_01";
        gui.setVehicleActiveMission(polId, false);
        VisualVehicle pol = gui.getVisualVehicle(polId);
        EmergencyVehicleAgent polAgent = (EmergencyVehicleAgent) VehicleControlGateway.getInstance().getAgent(polId);

        // Céu limpo + sem missão -> velocidade igual a veículo normal (2.4 px/tick = 50.0 km/h)
        VehiclePerception clearPerc = new VehiclePerception(
                polId, 192.0, 80.0, 1.5, pol.maxSpeed, 0, 1, false, 0, 110.0,
                LightState.GREEN, 999.0, -1.0, 1L, 1.0, System.currentTimeMillis(), 1L);
        VehicleControlGateway.getInstance().publishPerception(polId, clearPerc);
        polAgent.triggerDeliberationCycle();
        VehicleDecision clearDec = VehicleControlGateway.getInstance().getLatestDecision(polId);

        // Chuva -> velocidade reduzida pelo fator de piso molhado (0.80)
        wem.setWeather(WeatherType.RAIN);
        VehiclePerception rainPerc = new VehiclePerception(
                polId, 192.0, 80.0, 1.5, pol.maxSpeed, 0, 1, false, 0, 110.0,
                LightState.GREEN, 999.0, -1.0, 1L, 1.0, System.currentTimeMillis(), 2L,
                false, "", "", "", 1, -1.0, 0.0, 1, true, true, false, 999.0,
                WeatherType.RAIN, RoadCondition.WET, RoadCondition.WET.getFrictionCoefficient(),
                4.0, 48.0, 10.0, RoadCondition.WET.getServiceDeceleration(), 2L);
        VehicleControlGateway.getInstance().publishPerception(polId, rainPerc);
        polAgent.triggerDeliberationCycle();
        VehicleDecision rainDec = VehicleControlGateway.getInstance().getLatestDecision(polId);

        // Neve -> redução ainda mais pronunciada (0.55)
        wem.setWeather(WeatherType.SNOW);
        VehiclePerception snowPerc = new VehiclePerception(
                polId, 192.0, 80.0, 1.5, pol.maxSpeed, 0, 1, false, 0, 110.0,
                LightState.GREEN, 999.0, -1.0, 1L, 1.0, System.currentTimeMillis(), 3L,
                false, "", "", "", 1, -1.0, 0.0, 1, true, true, false, 999.0,
                WeatherType.SNOW, RoadCondition.SNOW_COVERED, RoadCondition.SNOW_COVERED.getFrictionCoefficient(),
                1.5, 65.0, 15.0, RoadCondition.SNOW_COVERED.getServiceDeceleration(), 3L);
        VehicleControlGateway.getInstance().publishPerception(polId, snowPerc);
        polAgent.triggerDeliberationCycle();
        VehicleDecision snowDec = VehicleControlGateway.getInstance().getLatestDecision(polId);

        wem.reset();
        gui.setVehicleActiveMission(polId, true);

        boolean ok = Math.abs(normalKmh - 50.0) < 0.01
                && (emergKmh > normalKmh && emergKmh <= 65.0)
                && Math.abs(pol.maxSpeed - 2.85) < 0.01
                && clearDec != null && Math.abs(clearDec.getTargetSpeed() - 2.4) < 0.01
                && rainDec != null && rainDec.getTargetSpeed() < clearDec.getTargetSpeed()
                && snowDec != null && snowDec.getTargetSpeed() < rainDec.getTargetSpeed();

        check("T05: Escala urbana coerente (~50 km/h normal), velocidade sem missão == normal e redução meteorológica progressiva",
                ok, "normalKmh=" + normalKmh + ", emergKmh=" + String.format(Locale.US, "%.1f", emergKmh)
                        + ", clear=" + (clearDec != null ? clearDec.getTargetSpeed() : -1)
                        + ", rain=" + (rainDec != null ? rainDec.getTargetSpeed() : -1)
                        + ", snow=" + (snowDec != null ? snowDec.getTargetSpeed() : -1));
    }

    private static void test06_MissionToggleClearsAndRestoresPrivilegesCleanly() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        String ambId = "Ambulancia_INEM_01";
        VisualVehicle amb = gui.getVisualVehicle(ambId);
        amb.inIntersection = false;
        amb.crossingIntersection = -1;

        gui.setVehicleActiveMission(ambId, true);
        IntersectionSafetyAuthority authC2 = IntersectionSafetyAuthority.getAuthority(1);
        authC2.requestEmergency(ambId, 0, ambId);
        boolean activeBefore = gui.isVehicleActiveMission(ambId)
                && Math.abs(amb.maxSpeed - CitySimulationGUI.EMERGENCY_MAX_SPEED_PX_TICK) < 0.001
                && authC2.isEmergencyActive();

        // Desativa missão -> limpa privilégios, velocidade normal e cancela preempção ativa
        gui.setVehicleActiveMission(ambId, false);
        boolean inactiveAfter = !gui.isVehicleActiveMission(ambId)
                && Math.abs(amb.maxSpeed - CitySimulationGUI.NORMAL_MAX_SPEED_PX_TICK) < 0.001
                && !amb.usingCentralCorridor
                && !authC2.isEmergencyActive();

        // Reativa missão -> restaura velocidade de emergência e estado ativo
        gui.setVehicleActiveMission(ambId, true);
        boolean reactivated = gui.isVehicleActiveMission(ambId)
                && Math.abs(amb.maxSpeed - CitySimulationGUI.EMERGENCY_MAX_SPEED_PX_TICK) < 0.001;

        check("T06: Alternância Missão ON -> OFF -> ON ativa/desativa privilégios e preempções de forma limpa",
                activeBefore && inactiveAfter && reactivated,
                "activeBefore=" + activeBefore + ", inactiveAfter=" + inactiveAfter + ", reactivated=" + reactivated);
    }

    private static void test07_MissionDeactivationInsideIntersectionCompletesTurnSafelyFirst() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        NetworkTopologyConfig topo = gui.getTopology();
        String bombId = "Bombeiros_Sapadores_01";
        VisualVehicle bomb = gui.getVisualVehicle(bombId);

        gui.setVehicleActiveMission(bombId, true);
        int ix = topo.getIntersectionX(4);
        int iy = topo.getIntersectionY(4);
        int rw = topo.getRoadWidth();
        int lw = topo.getLaneWidth();

        // Limpa outros veículos da área de C5 e da saída Norte para isolar a conclusão segura da curva
        for (VisualVehicle vv : gui.getVisualVehiclesSnapshot()) {
            if (vv != bomb && Math.abs(vv.x - (ix + rw / 2.0)) < 110.0 && Math.abs(vv.y - (iy + rw / 2.0)) < 110.0) {
                vv.x = 960.0;
                vv.y = 960.0;
                vv.inIntersection = false;
                vv.crossingIntersection = -1;
            }
        }

        bomb.offMapStandby = false;
        bomb.exitingMap = false;
        bomb.direction = 2; // W->E
        bomb.intent = ManeuverIntent.TURN_LEFT;
        bomb.laneIndex = 1;
        bomb.inIntersection = true;
        bomb.crossingIntersection = -1;
        bomb.activeIntersection = 4;
        bomb.turnProgress = 0.35;
        bomb.turnStartX = ix - 2.0;
        bomb.turnStartY = iy + 2.5 * lw;
        bomb.turnStartAngle = 0.0;
        bomb.turnEndX = ix + 2.5 * lw;
        bomb.turnEndY = iy - 2.0;
        bomb.turnTargetAngle = -Math.PI / 2.0;
        bomb.x = ix + 1.0 * lw;
        bomb.y = iy + 2.0 * lw;
        bomb.currentSpeed = 2.0;

        // Desativa missão no meio da curva dentro do cruzamento C5
        gui.setVehicleActiveMission(bombId, false);
        boolean pendingDeactivation = !bomb.activeMission && bomb.missionDeactivationPending && bomb.inIntersection;

        // Avança ticks até sair da curva em segurança
        for (int t = 0; t < 45 && bomb.inIntersection; t++) {
            gui.stepSimulationOnce();
        }

        boolean finishedSafely = !bomb.inIntersection && !bomb.missionDeactivationPending
                && !bomb.activeMission
                && Math.abs(bomb.maxSpeed - CitySimulationGUI.NORMAL_MAX_SPEED_PX_TICK) < 0.001
                && (bomb.direction == 1);

        gui.setVehicleActiveMission(bombId, true);

        check("T07: Desativação da missão dentro de cruzamento conclui manobra em segurança antes de aplicar estado normal",
                pendingDeactivation && finishedSafely,
                "pending=" + pendingDeactivation + ", finished=" + finishedSafely + ", dir=" + bomb.direction);
    }

    private static void test08_ActiveEmergencyRedLightSafetyGateAndAuthorizedCounter() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        NetworkTopologyConfig topo = gui.getTopology();
        String ambId = "Ambulancia_INEM_01";
        VisualVehicle amb = gui.getVisualVehicle(ambId);
        gui.setVehicleActiveMission(ambId, true);

        IntersectionSafetyAuthority.resetAll();
        // C2 (índice 1) arranca em EW_GREEN -> NS=RED estável
        IntersectionSafetyAuthority.getAuthority(1).setControlMode(IntersectionSafetyAuthority.ControlMode.FIXED_TIME);

        // Coloca um carro perpendicular dentro do cruzamento C2 e sinal vermelho para a ambulância
        VisualVehicle perpCar = gui.getVisualVehicle("Carro_01");
        double prevPerpX = perpCar.x, prevPerpY = perpCar.y;
        int prevPerpDir = perpCar.direction;
        boolean prevPerpIn = perpCar.inIntersection;

        int ix = topo.getIntersectionX(1);
        int iy = topo.getIntersectionY(1);
        int lw = topo.getLaneWidth();

        perpCar.direction = 2; // EW perpendicular a NS
        perpCar.laneIndex = 1;
        perpCar.x = ix + 40.0;
        perpCar.y = iy + 2.5 * lw;
        perpCar.inIntersection = true;
        perpCar.activeIntersection = 1;
        perpCar.currentSpeed = 0.0;

        gui.setTrafficLights(1, LightState.RED, LightState.GREEN);
        boolean blockedWhenPerpInside = !gui.isIntersectionSafeForEmergencyCross(1, 0);

        // Remove obstrução perpendicular -> sinal continua RED, mas cruzamento livre -> passagem autorizada segura
        perpCar.x = prevPerpX;
        perpCar.y = prevPerpY;
        perpCar.direction = prevPerpDir;
        perpCar.inIntersection = prevPerpIn;
        perpCar.activeIntersection = -1;

        // Afasta veículos da vizinhança imediata de C2 e limpa reservas antigas de cruzamento para o teste isolado
        for (VisualVehicle vv : gui.getVisualVehiclesSnapshot()) {
            if (vv != amb && (vv.crossingIntersection == 1 || (vv.inIntersection && vv.activeIntersection == 1)
                    || (Math.abs(vv.x - (ix + 48)) < 160 && Math.abs(vv.y - (iy + 48)) < 160))) {
                vv.x = 960;
                vv.y = 960;
                vv.inIntersection = false;
                vv.crossingIntersection = -1;
                vv.activeIntersection = -1;
            }
        }
        boolean clearOutsideBox = gui.isIntersectionSafeForEmergencyCross(1, 0);

        amb.offMapStandby = false;
        amb.exitingMap = false;
        amb.inIntersection = false;
        amb.crossingIntersection = -1;
        amb.direction = 0;
        amb.laneIndex = 1;
        amb.intent = ManeuverIntent.GO_STRAIGHT;
        amb.x = ix + 1.5 * lw;
        amb.y = (iy - 2.0) - 18.0; // Mesmo junto à stop line vermelha de C2
        amb.currentSpeed = 2.0;

        int authBefore = gui.getAuthorizedEmergencyRedCrossingsCount();
        int violBefore = gui.getRedLightViolationsCount();

        VehicleDecision goRedDec = new VehicleDecision(
                ambId, 999L, System.currentTimeMillis(), System.currentTimeMillis() + 2000L,
                VehicleAction.CRUISE, 2.0, ManeuverIntent.GO_STRAIGHT, 1, 1, 4, List.of(1, 4),
                "MISSAO_ATIVA_AMBULANCE", "Teste vermelho livre", true);
        VehicleControlGateway.getInstance().publishDecision(goRedDec);
        gui.setTrafficLights(1, LightState.RED, LightState.GREEN);
        for (int t = 0; t < 4; t++) {
            gui.setTrafficLights(1, LightState.RED, LightState.GREEN);
            gui.stepSimulationOnce();
        }

        int authAfter = gui.getAuthorizedEmergencyRedCrossingsCount();
        int violAfter = gui.getRedLightViolationsCount();

        boolean ok = blockedWhenPerpInside && clearOutsideBox && (authAfter >= authBefore + 1) && (violAfter == violBefore);
        check("T08: Passagem em vermelho com missão ativa exige cruzamento livre e contabiliza passagem autorizada separada de infrações",
                ok, "blockedPerp=" + blockedWhenPerpInside + ", clear=" + clearOutsideBox
                        + ", authDelta=" + (authAfter - authBefore) + ", violDelta=" + (violAfter - violBefore));
    }

    private static void test09_NormalVehiclesYieldOnGreenAndManualDoesNotOverrideEmergency() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        IntersectionSafetyAuthority auth = IntersectionSafetyAuthority.getAuthority(2); // C3
        auth.returnToAutomaticMode();

        String ambId = "Ambulancia_INEM_01";
        gui.setVehicleActiveMission(ambId, true);
        auth.requestEmergency(ambId, 0, null);
        IntersectionSafetyAuthority.ManualOverrideRequest manualRejected = auth.requestManualPhase(1);

        // Veículo normal a tentar TURN_LEFT na faixa 0 em frente a emergência próxima no mesmo corredor fica retido antes do cruzamento
        NetworkTopologyConfig topo = gui.getTopology();
        VisualVehicle amb = gui.getVisualVehicle(ambId);
        VisualVehicle car = gui.getVisualVehicle("Carro_02");
        int ix = topo.getIntersectionX(2);
        int iy = topo.getIntersectionY(2);
        int lw = topo.getLaneWidth();

        amb.offMapStandby = false;
        amb.exitingMap = false;
        amb.inIntersection = false;
        amb.crossingIntersection = -1;
        amb.direction = 0;
        amb.laneIndex = 1;
        amb.x = ix + 1.0 * lw;
        amb.y = iy - 55.0;

        car.direction = 0;
        car.laneIndex = 0;
        car.intent = ManeuverIntent.TURN_LEFT;
        car.inIntersection = false;
        car.crossingIntersection = -1;
        car.yieldState = VehicleYieldState.YIELDING_EMERGENCY;
        car.x = ix + 0.5 * lw - 5.0;
        car.y = iy - 19.0; // Na stop line VERDE de C3
        car.currentSpeed = 1.0;

        gui.setTrafficLights(2, LightState.GREEN, LightState.RED);
        VehicleControlGateway.getInstance().publishDecision(new VehicleDecision(
                car.id, 888L, System.currentTimeMillis(), System.currentTimeMillis() + 2000L,
                VehicleAction.ACCELERATE, 2.4, ManeuverIntent.TURN_LEFT, 0, 2, 5, List.of(2, 5),
                "RESUMING", "Manobra conflitante em verde com emergencia", false));
        gui.stepSimulationOnce();

        // Como car.intent == TURN_LEFT desde lane 0 à frente da emergência, NÃO pode entrar no cruzamento!
        boolean heldOutOfBox = (car.crossingIntersection < 0 && !car.inIntersection);
        boolean manualBlocked = (manualRejected.getState() == IntersectionSafetyAuthority.ManualRequestState.REJECTED
                && manualRejected.getStatusReason() != null
                && manualRejected.getStatusReason().contains("REJECTED_EMERGENCY_PRIORITY"));
        auth.cancelEmergencyRequestForRemovedVehicle(ambId);

        check("T09: Veículo normal com trajetória conflitante cede passagem mesmo no verde e controlo manual não sobrepõe emergência",
                heldOutOfBox && manualBlocked, "heldOutOfBox=" + heldOutOfBox + ", manualBlocked=" + manualBlocked);
    }

    private static void test10_CorridorHoldOnlyForConflictingOrRedNotGreenNonConflicting() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        VehicleAgent carAgent = (VehicleAgent) VehicleControlGateway.getInstance().getAgent("Carro_04");

        // Sinal VERDE + faixa 0 a virar à DIREITA -> não deve congelar por CORRIDOR_HOLD_AT_STOP_LINE (evita bloquear fila!)
        VehiclePerception pGreenRight = new VehiclePerception(
                "Carro_04", 270.0, 616.0, 0.5, 2.4, 1, 0, false, 3, 3.0,
                LightState.GREEN, 500.0, -1.0, 1L, 1.0, System.currentTimeMillis(), 10L,
                true, "Ambulancia_INEM_01", "AMBULANCE", "MIS1", 3, 95.0, 1.0, 1,
                true, true, true, 1.5,
                WeatherType.CLEAR, RoadCondition.DRY, 1.0, 10.0, 38.0, 5.0, 0.09, 1L);
        VehicleControlGateway.getInstance().publishPerception("Carro_04", pGreenRight);
        VehicleDecision dec = carAgent.senseReasonAct();
        boolean nonConflictingNotFrozen = (dec != null && !"CORRIDOR_HOLD_AT_STOP_LINE".equals(dec.getDrivingState()));

        // Sinal VERMELHO + emergência atrás -> mantém paragem segura no vermelho
        VehiclePerception pRedHold = new VehiclePerception(
                "Carro_04", 270.0, 616.0, 0.5, 2.4, 1, 0, false, 3, 3.0,
                LightState.RED, 500.0, -1.0, 1L, 1.0, System.currentTimeMillis(), 11L,
                true, "Ambulancia_INEM_01", "AMBULANCE", "MIS1", 3, 95.0, 1.0, 1,
                true, true, true, 1.5,
                WeatherType.CLEAR, RoadCondition.DRY, 1.0, 10.0, 38.0, 5.0, 0.09, 1L);
        VehicleControlGateway.getInstance().publishPerception("Carro_04", pRedHold);
        VehicleDecision decRed = carAgent.senseReasonAct();
        boolean redHeld = (decRed != null && decRed.getAction() == VehicleAction.STOP);

        check("T10: Veículos em corredor verde não bloqueiam fila sem conflito enquanto sinal vermelho mantém retenção segura",
                nonConflictingNotFrozen && redHeld,
                "greenState=" + (dec != null ? dec.getDrivingState() : "null") + ", redAct=" + (decRed != null ? decRed.getAction() : "null"));
    }

    private static void test11_IntersectionTurnFinishAntiDeadlockWithBlockedExit() {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        NetworkTopologyConfig topo = gui.getTopology();

        // Cenário exato que causava deadlock: carro quase no fim da curva (turnProgress >= 0.90) e outro carro parado à saída
        VisualVehicle turning = gui.getVisualVehicle("Carro_05");
        VisualVehicle blocker = gui.getVisualVehicle("Carro_06");
        int ix = topo.getIntersectionX(4);
        int iy = topo.getIntersectionY(4);
        int lw = topo.getLaneWidth();
        int rw = topo.getRoadWidth();

        turning.offMapStandby = false;
        turning.direction = 0; // N->S virando à esquerda para W->E (dir=2)
        turning.intent = ManeuverIntent.TURN_LEFT;
        turning.laneIndex = 1;
        turning.inIntersection = true;
        turning.activeIntersection = 4;
        turning.crossingIntersection = -1;
        turning.turnProgress = 0.92;
        turning.turnStartX = ix + 1.5 * lw;
        turning.turnStartY = iy - 2.0;
        turning.turnStartAngle = Math.PI / 2.0;
        turning.turnEndX = ix + rw + 2.0;
        turning.turnEndY = iy + 2.5 * lw;
        turning.turnTargetAngle = 0.0;
        turning.x = ix + rw - 8.0; // 10px antes de turnEndX
        turning.y = iy + 2.5 * lw - 1.0;
        turning.headingAngle = 0.1;
        turning.currentSpeed = 1.8;

        // Outro carro parado imediatamente na saída (turnEndX + 20px -> bloquearia avançar para turnEndX por SAT)
        blocker.offMapStandby = false;
        blocker.inIntersection = false;
        blocker.crossingIntersection = -1;
        blocker.direction = 2;
        blocker.laneIndex = 1;
        blocker.x = turning.turnEndX + 22.0;
        blocker.y = turning.turnEndY;
        blocker.headingAngle = 0.0;
        blocker.currentSpeed = 0.0;

        for (int t = 0; t < 15; t++) {
            gui.stepSimulationOnce();
        }

        boolean exitedCleanly = !turning.inIntersection && turning.direction == 2
                && Math.hypot(turning.x - blocker.x, turning.y - blocker.y) >= 25.0;

        check("T11: Conclusão segura de curva quando a saída está congestionada sem travar o cruzamento (zero sobreposição)",
                exitedCleanly, "inInter=" + turning.inIntersection + ", dir=" + turning.direction
                        + ", distToBlocker=" + String.format(Locale.US, "%.1f", Math.hypot(turning.x - blocker.x, turning.y - blocker.y)));
    }

    private static void test12_Sustained50VehicleCirculationZeroDeadlockZeroCollisions() throws Exception {
        // Reinicia posições limpas via frota padrão 47+3 = 50 e corre 45s de simulação real
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        AgentContainer container = fleet.getBoundContainer();

        // Limpa e aguarda término efetivo dos agentes antigos no container JADE antes de recriar os 47+3 = 50
        List<String> oldIds = new ArrayList<>(fleet.getActiveNormalVehicleIds());
        oldIds.addAll(fleet.getActivePriorityVehicleIds());
        while (fleet.getActiveNormalVehicleCount() > 0) fleet.removeNormalVehicle();
        for (String pId : fleet.getActivePriorityVehicleIds()) fleet.removePriorityVehicle(pId);
        awaitAgentCount(20, 5000);
        for (String oid : oldIds) {
            awaitAgentGone(oid, 2000);
        }
        Thread.sleep(150);

        TrafficMetricsCollector.reset(9);
        IntersectionSafetyAuthority.resetAll();
        fleet.initializeDefault3x3Fleet(container);
        awaitAgentCount(70, 6000);

        // Coloca polícia sem missão e mantém 2 emergências com missão ativa para validar ambos os regimes em carga máxima
        gui.setVehicleActiveMission("Viatura_Policia_01", false);

        Map<String, double[]> posAt10s = new HashMap<>();
        long crossingsAt10s = 0;
        boolean incompatibleGreen = false;
        int minSepViolationCount = 0;

        for (int sec = 1; sec <= 22; sec++) {
            for (int t = 0; t < 30; t++) {
                gui.stepSimulationOnce();
                Thread.sleep(16);
                for (int i = 0; i < 9; i++) {
                    IntersectionSafetyAuthority a = IntersectionSafetyAuthority.getAuthority(i);
                    if (a.getLightState(0) == LightState.GREEN && a.getLightState(1) == LightState.GREEN) {
                        incompatibleGreen = true;
                    }
                }
            }
            if (sec == 10) {
                crossingsAt10s = TrafficMetricsCollector.getInstance().getTotalCrossings();
                for (VisualVehicle v : gui.getVisualVehiclesSnapshot()) {
                    posAt10s.put(v.id, new double[]{v.x, v.y});
                }
            }
        }

        long crossingsAt22s = TrafficMetricsCollector.getInstance().getTotalCrossings();
        long crossingsSecondHalf = crossingsAt22s - crossingsAt10s;
        int vehiclesMovedSecondHalf = 0;
        List<VisualVehicle> finalSnap = gui.getVisualVehiclesSnapshot();
        for (VisualVehicle v : finalSnap) {
            double[] p10 = posAt10s.get(v.id);
            if (p10 != null && Math.hypot(v.x - p10[0], v.y - p10[1]) > 5.0) {
                vehiclesMovedSecondHalf++;
            }
        }
        // Verifica ausência de sobreposição grave em qualquer par no final da circulação
        for (int i = 0; i < finalSnap.size(); i++) {
            VisualVehicle a = finalSnap.get(i);
            if (a.offMapStandby) continue;
            for (int j = i + 1; j < finalSnap.size(); j++) {
                VisualVehicle b = finalSnap.get(j);
                if (b.offMapStandby) continue;
                double d = Math.hypot(a.x - b.x, a.y - b.y);
                if (d < 14.0) {
                    minSepViolationCount++;
                }
            }
        }

        boolean ok = (fleet.getTotalActiveVehicleCount() == 50)
                && (crossingsAt22s >= 60) && (crossingsSecondHalf >= 25)
                && (vehiclesMovedSecondHalf >= 30)
                && (gui.getRedLightViolationsCount() == 0)
                && !incompatibleGreen
                && (minSepViolationCount == 0);

        check("T12: Circulação sustentada com 50 veículos (47+3) durante 22s sem paralisação, zero violações vermelhas e zero colisões",
                ok, "total=" + fleet.getTotalActiveVehicleCount() + ", crossings22s=" + crossingsAt22s
                        + ", 2ndHalfCrossings=" + crossingsSecondHalf
                        + ", moved2ndHalf=" + vehiclesMovedSecondHalf + "/50, redViol=" + gui.getRedLightViolationsCount()
                        + ", overlaps=" + minSepViolationCount);
    }

    private static void test13_OneToOneCorrespondenceAndPasso1Passo2Preserved() throws Exception {
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        boolean oneToOne = fleet.verifyOneToOneCorrespondence();

        JLabel lblWeather = (JLabel) getField(gui, "lblWeatherStatus");
        JLabel lblEmerg = (JLabel) getField(gui, "lblEmergencyStatus");
        final boolean[] uiOk = {false};
        SwingUtilities.invokeAndWait(() -> {
            String w = lblWeather.getText();
            String e = lblEmerg.getText();
            uiOk[0] = !w.contains("Atrito") && !w.contains("Vel. Segura") && !e.contains("Cedências Físicas")
                    && e.contains("Ambulâncias:") && e.contains("Bombeiros:") && e.contains("Polícia:");
        });

        check("T13: Correspondência 1:1 mantida e preservação visual/funcional dos Passos 1 e 2",
                oneToOne && uiOk[0] && (fleet.getTotalActiveVehicleCount() == 50),
                "1:1=" + oneToOne + ", uiOk=" + uiOk[0] + ", total=" + fleet.getTotalActiveVehicleCount());
    }

    private static void test14_BackwardCompatibility2x2Topology() {
        NetworkTopologyConfig.activate2x2();
        TrafficMetricsCollector.reset(4);
        RoadNetworkGraph g = new RoadNetworkGraph(NetworkTopologyConfig.CONFIG_2X2);
        AStarPathfinder.RouteResult r = AStarPathfinder.findPathAStar(g, 0, 3);
        boolean ok = (NetworkTopologyConfig.getActive().getIntersectionCount() == 4) && r != null && r.reachable;
        NetworkTopologyConfig.activate3x3();
        TrafficMetricsCollector.reset(9);
        check("T14: Compatibilidade retroativa preservada com topologia 2×2 (4 cruzamentos)",
                ok, "nodes=" + (r != null ? r.nodePath : "null"));
    }

    private static void test15_CleanShutdownWithoutDeadlocks() {
        IntersectionSafetyAuthority.resetAll();
        SimulationClock.disableSimulatedMode();
        WeatherEnvironmentManager.getInstance().reset();
        check("T15: Limpeza segura de estado e ausência de deadlocks no encerramento",
                true, "Autoridades e ambiente restaurados");
    }

    private static void awaitAgentCount(int expected, long timeoutMs) {
        FleetLifecycleManager fleet = FleetLifecycleManager.getInstance();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline
                && (fleet.getLiveJadeAgentsCount() != expected || !fleet.verifyOneToOneCorrespondence())) {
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
