package environment;

import jade.wrapper.AgentContainer;
import jade.wrapper.AgentController;

import java.awt.Color;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Gestor Centralizado do Ciclo de Vida da Frota e de Agentes JADE (Fase 6.1 — R2, R3, R4).
 *
 * Responsabilidades:
 * 1. Garantir o limite global estrito de {@link #MAX_TOTAL_VEHICLES} (50) veículos ativos na rede
 *    (normais + prioritários <= 50, arranque padrão 3×3: 47 normais + 3 prioritários = 50 veículos).
 * 2. Incluir todas as viaturas (normais e prioritárias) na capacidade global máxima de 50 veículos.
 * 3. Manter a correspondência estrita 1:1 entre cada veículo gráfico ({@link CitySimulationGUI.VisualVehicle})
 *    e o respetivo agente JADE real ({@link agents.VehicleAgent} ou {@link agents.EmergencyVehicleAgent}).
 * 4. Disponibilizar APIs thread-safe para adicionar e remover veículos normais e prioritários em execução
 *    sem recursos órfãos e libertando capacidade global ao remover qualquer viatura.
 * 5. Impedir sobreposição física de veículos nas posições de spawn.
 * 6. Auditar a contagem real de agentes JADE ativos na configuração de referência (70 agentes em 3×3).
 *
 * @author Equipa de Desenvolvimento TrafficMAS - ISPGaya (Fase 6.1 / Passo 3)
 */
public final class FleetLifecycleManager {

    /** Limite máximo global obrigatório de veículos na rede (normais + prioritários <= 50). */
    public static final int MAX_TOTAL_VEHICLES = 50;

    /** Teto máximo absoluto de veículos normais (50 quando não existem prioritários ativos). */
    public static final int MAX_NORMAL_VEHICLES = MAX_TOTAL_VEHICLES;

    /** Configuração inicial padrão para a rede 3×3 (47 normais + 3 prioritários = 50 total). */
    public static final int DEFAULT_INITIAL_NORMAL_VEHICLES_3X3 = 47;

    /** Configuração inicial de veículos prioritários incluídos no limite global de 50 veículos. */
    public static final int DEFAULT_INITIAL_PRIORITY_VEHICLES_3X3 = 3;

    /** Paleta de cores distintas para viaturas regulares autónomas */
    private static final Color[] NORMAL_VEHICLE_PALETTE = {
        new Color(30, 155, 225),  // Azul urbano
        new Color(45, 185, 135),  // Verde esmeralda
        new Color(235, 145, 35),  // Âmbar dourado
        new Color(140, 95, 215),  // Violeta suave
        new Color(65, 115, 205),  // Azul cobalto
        new Color(40, 175, 175),  // Turquesa
        new Color(215, 95, 130),  // Carmim urbano
        new Color(100, 135, 165)  // Cinza aço
    };

    private static final FleetLifecycleManager INSTANCE = new FleetLifecycleManager();

    private volatile AgentContainer activeContainer = null;
    private final Map<String, AgentController> normalControllers = new ConcurrentHashMap<>();
    private final Map<String, AgentController> priorityControllers = new ConcurrentHashMap<>();
    private final Map<String, String> priorityCategories = new ConcurrentHashMap<>();
    private final Map<String, AgentController> infrastructureControllers = new ConcurrentHashMap<>();

    /** Registo em tempo real alimentado diretamente por setup() / takeDown() dos agentes JADE */
    private final Map<String, String> liveJadeAgentsByType = new ConcurrentHashMap<>();

    private final AtomicInteger sequenceCounter = new AtomicInteger(0);

    /**
     * Resultado estruturado de uma operação interativa de adição ou remoção de veículo normal (Fase 6.2).
     */
    public static final class LifecycleOperationResult {
        public final boolean success;
        public final String vehicleId;
        public final int activeNormalCount;
        public final int activePriorityCount;
        public final String message;

        public LifecycleOperationResult(boolean success, String vehicleId, int activeNormalCount,
                                        int activePriorityCount, String message) {
            this.success = success;
            this.vehicleId = vehicleId;
            this.activeNormalCount = activeNormalCount;
            this.activePriorityCount = activePriorityCount;
            this.message = message;
        }
    }

    private FleetLifecycleManager() {}

    public static FleetLifecycleManager getInstance() {
        return INSTANCE;
    }

    public synchronized void bindContainer(AgentContainer container) {
        this.activeContainer = container;
    }

    public AgentContainer getBoundContainer() {
        return activeContainer;
    }

    public AgentContainer getAgentContainer() {
        return activeContainer;
    }

    /**
     * Reinicia os registos do gestor de frota (usado entre testes ou reinicializações).
     */
    public synchronized void reset() {
        normalControllers.clear();
        priorityControllers.clear();
        priorityCategories.clear();
        infrastructureControllers.clear();
        liveJadeAgentsByType.clear();
        sequenceCounter.set(0);
        VehicleControlGateway.getInstance().clear();
    }

    /* =========================================================================
     * REGISTO DE CICLO DE VIDA DIRETO DOS AGENTES JADE (setup / takeDown)
     * ========================================================================= */

    public void registerLiveJadeAgent(String localName, String agentType) {
        if (localName != null && agentType != null) {
            liveJadeAgentsByType.put(localName, agentType);
        }
    }

    public void unregisterLiveJadeAgent(String localName) {
        if (localName != null) {
            liveJadeAgentsByType.remove(localName);
        }
    }

    public Map<String, String> getLiveJadeAgentsSnapshot() {
        return new LinkedHashMap<>(liveJadeAgentsByType);
    }

    public int getLiveJadeAgentsCount() {
        return liveJadeAgentsByType.size();
    }

    public int getLiveJadeAgentsCountByType(String simpleClassName) {
        int count = 0;
        for (String type : liveJadeAgentsByType.values()) {
            if (simpleClassName.equals(type)) {
                count++;
            }
        }
        return count;
    }

    public void registerInfrastructureController(String agentName, AgentController controller) {
        if (agentName != null && controller != null) {
            infrastructureControllers.put(agentName, controller);
        }
    }

    /* =========================================================================
     * GESTÃO DE FROTA DE VEÍCULOS NORMAIS (0 a 50) — R2 e R4
     * ========================================================================= */

    /**
     * Obtém o número de veículos normais atualmente ativos.
     */
    public int getActiveNormalVehicleCount() {
        return normalControllers.size();
    }

    public int getNormalVehicleCount() {
        return getActiveNormalVehicleCount();
    }

    /**
     * Obtém o limite global máximo de veículos na simulação (normais + prioritários = 50).
     */
    public int getMaxTotalVehicles() {
        return MAX_TOTAL_VEHICLES;
    }

    /**
     * Obtém o total combinado atual de veículos ativos (normais + prioritários).
     */
    public int getTotalActiveVehicleCount() {
        return normalControllers.size() + priorityControllers.size();
    }

    /**
     * Devolve o número de vagas livres restantes na capacidade global de 50 veículos.
     */
    public int getRemainingFleetCapacity() {
        return Math.max(0, MAX_TOTAL_VEHICLES - getTotalActiveVehicleCount());
    }

    /**
     * Obtém o limite máximo teórico de veículos normais (50 se 0 prioritários; caso contrário 50 - prioritários).
     */
    public int getMaxNormalVehicles() {
        return MAX_TOTAL_VEHICLES;
    }

    /**
     * Devolve o máximo efetivo de veículos normais face ao número atual de prioritários ativos.
     */
    public int getEffectiveMaxNormalVehicles() {
        return Math.max(0, MAX_TOTAL_VEHICLES - priorityControllers.size());
    }

    /**
     * Indica se é permitido adicionar mais um veículo normal (true se total normais + prioritários < 50).
     */
    public boolean isAddNormalVehicleAvailable() {
        return getTotalActiveVehicleCount() < MAX_TOTAL_VEHICLES;
    }

    /**
     * Indica se é permitido adicionar mais um veículo prioritário (true se total normais + prioritários < 50).
     */
    public boolean isAddPriorityVehicleAvailable() {
        return getTotalActiveVehicleCount() < MAX_TOTAL_VEHICLES;
    }

    /**
     * Indica se é possível remover um veículo normal (true se ativos > 0).
     */
    public boolean isRemoveNormalVehicleAvailable() {
        return !normalControllers.isEmpty();
    }

    /**
     * Devolve a lista ordenada de identificadores dos veículos normais ativos.
     */
    public List<String> getActiveNormalVehicleIds() {
        List<String> list = new ArrayList<>(normalControllers.keySet());
        Collections.sort(list);
        return list;
    }

    /**
     * Adiciona um novo veículo normal autónomo (agente JADE + objeto físico/gráfico 1:1),
     * gerando automaticamente um identificador único e posição de spawn sem sobreposição.
     *
     * @return Identificador do veículo criado ou {@code null} se o limite de 50 já tiver sido atingido.
     */
    public synchronized String addNormalVehicle() {
        if (!isAddNormalVehicleAvailable()) {
            return null;
        }
        String nextId = generateNextUniqueNormalId();
        boolean ok = addNormalVehicle(nextId);
        return ok ? nextId : null;
    }

    /**
     * Adiciona um veículo normal com identificador específico, respeitando o limite máximo de 50
     * e garantindo unicidade de ID, posição física sem sobreposição e rota A* válida.
     *
     * @param vehicleId Identificador único pretendido (ex: "Carro_01")
     * @return {@code true} se o agente JADE e o veículo visual foram criados com sucesso; {@code false} caso contrário
     */
    public synchronized boolean addNormalVehicle(String vehicleId) {
        if (vehicleId == null || vehicleId.trim().isEmpty()) {
            return false;
        }
        if (getTotalActiveVehicleCount() >= MAX_TOTAL_VEHICLES) {
            return false; // Limite global estrito de 50 veículos (normais + prioritários) atingido
        }
        if (getTotalActiveVehicleCount() >= MAX_TOTAL_VEHICLES) {
            return false; // Limite global estrito de 50 veículos (normais + prioritários) atingido
        }
        if (normalControllers.containsKey(vehicleId) || priorityControllers.containsKey(vehicleId)
                || infrastructureControllers.containsKey(vehicleId)) {
            return false; // Identificador duplicado proibido
        }
        if (activeContainer == null) {
            throw new IllegalStateException("Nenhum AgentContainer JADE está associado ao FleetLifecycleManager.");
        }

        int slotIndex = sequenceCounter.getAndIncrement();
        NetworkTopologyConfig topology = NetworkTopologyConfig.getActive();
        int direction = slotIndex % 4; // Distribuição equilibrada: 0=N->S, 1=S->N, 2=W->E, 3=E->W
        String road = (direction == 0 || direction == 1) ? "NS" : "EW";
        Color color = NORMAL_VEHICLE_PALETTE[slotIndex % NORMAL_VEHICLE_PALETTE.length];

        // 1. Registo físico/visual sem sobreposição e com rota A* calculada no grafo
        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        CitySimulationGUI.VisualVehicle visual = gui.spawnVehicleSafely(
                vehicleId, direction, color, false, "NORMAL", slotIndex);

        int originNode = (visual != null) ? visual.originIntersectionId : 0;
        int destNode = (visual != null) ? visual.destinationIntersectionId : (topology.getIntersectionCount() - 1);

        // 2. Criação e arranque do agente JADE real
        try {
            AgentController controller = activeContainer.createNewAgent(
                    vehicleId,
                    "agents.VehicleAgent",
                    new Object[] { road, direction, originNode, destNode }
            );
            normalControllers.put(vehicleId, controller);
            liveJadeAgentsByType.put(vehicleId, "VehicleAgent");
            controller.start();
            return true;
        } catch (Exception e) {
            normalControllers.remove(vehicleId);
            liveJadeAgentsByType.remove(vehicleId);
            gui.removeVehicle(vehicleId);
            System.err.println("[FleetLifecycleManager] Erro ao criar VehicleAgent " + vehicleId + ": " + e.getMessage());
            return false;
        }
    }

    /**
     * Remove o último veículo normal adicionado, libertando o agente JADE, o registo no DF,
     * o objeto gráfico na GUI e todas as referências internas.
     * NUNCA remove veículos prioritários.
     *
     * @return Identificador do veículo normal removido ou {@code null} se não existirem veículos normais ativos.
     */
    public synchronized String removeNormalVehicle() {
        if (normalControllers.isEmpty()) {
            return null;
        }
        List<String> ids = getActiveNormalVehicleIds();
        String targetId = ids.get(ids.size() - 1);
        return removeNormalVehicle(targetId) ? targetId : null;
    }

    /**
     * Remove um veículo normal específico pelo seu identificador.
     * Recusa estritamente remover veículos prioritários/emergência.
     *
     * @param vehicleId Identificador do veículo normal a remover
     * @return {@code true} se foi removido com sucesso; {@code false} se não existir ou for prioritário
     */
    public synchronized boolean removeNormalVehicle(String vehicleId) {
        if (vehicleId == null || priorityControllers.containsKey(vehicleId)) {
            // Proteção explícita: veículos prioritários nunca são afetados pela remoção de frota normal
            return false;
        }
        AgentController controller = normalControllers.remove(vehicleId);
        if (controller == null) {
            return false;
        }

        liveJadeAgentsByType.remove(vehicleId);
        VehicleControlGateway.getInstance().unregisterAgent(vehicleId);

        CitySimulationGUI gui = CitySimulationGUI.peekInstance();
        if (gui != null) {
            gui.removeVehicle(vehicleId);
        }

        try {
            controller.kill();
        } catch (Throwable ignored) {
            // O agente pode já estar em processo de encerramento
        }
        return true;
    }

    public boolean isJadeAgentAliveInContainer(String localName) {
        return isJadeAgentStillPresent(localName);
    }

    private boolean isJadeAgentStillPresent(String localName) {
        if (activeContainer == null || localName == null) {
            return false;
        }
        try {
            AgentController existing = activeContainer.getAgent(localName);
            return existing != null;
        } catch (Throwable notFound) {
            return false;
        }
    }

    private String generateNextUniqueNormalId() {
        for (int i = 1; i <= 9999; i++) {
            String candidate = String.format(Locale.US, "Carro_%02d", i);
            if (!normalControllers.containsKey(candidate)
                    && !priorityControllers.containsKey(candidate)
                    && !liveJadeAgentsByType.containsKey(candidate)
                    && !isJadeAgentStillPresent(candidate)) {
                return candidate;
            }
        }
        return "Carro_" + System.nanoTime();
    }

    /* =========================================================================
     * GESTÃO DE VEÍCULOS PRIORITÁRIOS / EMERGÊNCIA (FORA DO LIMITE DE 50) — R3
     * ========================================================================= */

    /**
     * Obtém a quantidade de veículos prioritários ativos (excluídos do limite de 50 normais).
     */
    public int getActivePriorityVehicleCount() {
        return priorityControllers.size();
    }

    public List<String> getActivePriorityVehicleIds() {
        List<String> list = new ArrayList<>(priorityControllers.keySet());
        Collections.sort(list);
        return list;
    }

    public boolean isNormalVehicle(String vehicleId) {
        return vehicleId != null && normalControllers.containsKey(vehicleId);
    }

    public boolean isPriorityVehicle(String vehicleId) {
        return vehicleId != null && priorityControllers.containsKey(vehicleId);
    }

    public String getPriorityVehicleCategory(String vehicleId) {
        if (vehicleId == null) return null;
        return priorityCategories.get(vehicleId);
    }

    public static String normalizePriorityCategory(String category, String vehicleId) {
        if (category != null && !category.trim().isEmpty()) {
            String upper = category.trim().toUpperCase(Locale.ROOT);
            if (upper.equals("AMBULANCE") || upper.equals("AMBULANCIA")) return "AMBULANCE";
            if (upper.equals("FIRE_TRUCK") || upper.equals("BOMBEIROS") || upper.equals("FIRE")) return "FIRE_TRUCK";
            if (upper.equals("POLICE") || upper.equals("POLICIA")) return "POLICE";
            return upper;
        }
        if (vehicleId != null) {
            String lower = vehicleId.toLowerCase(Locale.ROOT);
            if (lower.contains("bombeir") || lower.contains("fire")) return "FIRE_TRUCK";
            if (lower.contains("polici")) return "POLICE";
            if (lower.contains("ambul")) return "AMBULANCE";
        }
        return "AMBULANCE";
    }

    public int getPriorityVehicleCountByCategory(String category) {
        String normalizedTarget = normalizePriorityCategory(category, null);
        int count = 0;
        for (Map.Entry<String, String> entry : priorityCategories.entrySet()) {
            if (priorityControllers.containsKey(entry.getKey())
                    && normalizedTarget.equals(entry.getValue())) {
                count++;
            }
        }
        return count;
    }

    public int getActiveAmbulanceCount() {
        return getPriorityVehicleCountByCategory("AMBULANCE");
    }

    public int getActiveFireTruckCount() {
        return getPriorityVehicleCountByCategory("FIRE_TRUCK");
    }

    public int getActivePoliceCount() {
        return getPriorityVehicleCountByCategory("POLICE");
    }

    public Map<String, Integer> getPriorityCountsByCategory() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("AMBULANCE", getActiveAmbulanceCount());
        counts.put("FIRE_TRUCK", getActiveFireTruckCount());
        counts.put("POLICE", getActivePoliceCount());
        return counts;
    }

    /**
     * Remove de forma controlada um veículo prioritário específico (Ambulância, Bombeiros ou Polícia),
     * encerrando o respetivo agente JADE (EmergencyVehicleAgent), libertando preempções semafóricas
     * e missões ativas, limpando registos no Gateway/DF e removendo a viatura da simulação e da GUI.
     *
     * @param vehicleId Identificador do veículo prioritário a remover
     * @return {@code true} se o veículo prioritário foi removido com sucesso; {@code false} caso contrário
     */
    public synchronized boolean removePriorityVehicle(String vehicleId) {
        if (vehicleId == null) {
            return false;
        }
        AgentController controller = priorityControllers.remove(vehicleId);
        if (controller == null) {
            return false;
        }
        priorityCategories.remove(vehicleId);

        // 1. Sinaliza o agente antes de encerrar para cancelar a missão e evitar novos envios FIPA
        jade.core.Agent liveAgent = VehicleControlGateway.getInstance().getAgent(vehicleId);
        if (liveAgent instanceof agents.EmergencyVehicleAgent) {
            ((agents.EmergencyVehicleAgent) liveAgent).prepareForRemoval();
        }

        // 2. Liberta imediatamente qualquer pedido de preempção ativo ou em fila em todos os cruzamentos
        int interCount = NetworkTopologyConfig.getActive().getIntersectionCount();
        for (int i = 0; i < interCount; i++) {
            IntersectionSafetyAuthority.getAuthority(i).cancelEmergencyRequestForRemovedVehicle(vehicleId);
        }

        // 3. Limpa registos internos e do Gateway
        liveJadeAgentsByType.remove(vehicleId);
        VehicleControlGateway.getInstance().unregisterAgent(vehicleId);

        // 4. Remove do motor físico/visual (impede reentrada automática e liberta veículos em cedência)
        CitySimulationGUI gui = CitySimulationGUI.peekInstance();
        if (gui != null) {
            gui.removeVehicle(vehicleId);
        }

        // 5. Encerra o agente JADE de forma controlada (invoca takeDown e desregista do DF/AMS)
        try {
            controller.kill();
        } catch (Throwable ignored) {
            // O agente pode já estar em processo de encerramento
        }
        return true;
    }

    /**
     * Remove qualquer veículo gerido pelo seu identificador, quer pertença à frota normal ou prioritária.
     */
    public synchronized boolean removeVehicle(String vehicleId) {
        if (vehicleId == null) {
            return false;
        }
        if (normalControllers.containsKey(vehicleId)) {
            return removeNormalVehicle(vehicleId);
        }
        if (priorityControllers.containsKey(vehicleId)) {
            return removePriorityVehicle(vehicleId);
        }
        return false;
    }

    /**
     * Cria e inicia um veículo prioritário (EmergencyVehicleAgent) incluído no limite global de 50 veículos.
     *
     * @param vehicleId Identificador único (ex: "Ambulancia_INEM_01", "Bombeiros_Sapadores_01", "Viatura_Policia_01")
     * @param direction Direção inicial (0=N->S, 1=S->N, 2=W->E, 3=E->W)
     * @param category Categoria da viatura ("AMBULANCE", "FIRE_TRUCK", "POLICE", "AUTHORIZED_PRIORITY")
     * @param urgencyLevel Nível de urgência da missão (1=Normal, 2=Elevada, 3=Crítica)
     * @param activeMission Indica se a missão prioritária está ativa
     * @return {@code true} se criado com sucesso
     */
    public synchronized boolean addPriorityVehicle(String vehicleId, int direction, String category,
                                                   int urgencyLevel, boolean activeMission) {
        if (vehicleId == null || vehicleId.trim().isEmpty()) {
            return false;
        }
        if (getTotalActiveVehicleCount() >= MAX_TOTAL_VEHICLES) {
            return false; // Limite global estrito de 50 veículos (normais + prioritários) atingido
        }
        if (normalControllers.containsKey(vehicleId) || priorityControllers.containsKey(vehicleId)
                || infrastructureControllers.containsKey(vehicleId)) {
            return false;
        }
        if (activeContainer == null) {
            throw new IllegalStateException("Nenhum AgentContainer JADE está associado ao FleetLifecycleManager.");
        }

        String normalizedCategory = normalizePriorityCategory(category, vehicleId);
        String road = (direction == 0 || direction == 1) ? "NS" : "EW";
        Color color = resolvePriorityColor(normalizedCategory);
        int slotIndex = 100 + priorityControllers.size();

        CitySimulationGUI gui = CitySimulationGUI.getInstance();
        gui.spawnVehicleSafely(vehicleId, direction, color, true, normalizedCategory, slotIndex);
        gui.setVehicleActiveMission(vehicleId, activeMission);

        try {
            AgentController controller = activeContainer.createNewAgent(
                    vehicleId,
                    "agents.EmergencyVehicleAgent",
                    new Object[] { road, direction, normalizedCategory, urgencyLevel, activeMission }
            );
            priorityControllers.put(vehicleId, controller);
            priorityCategories.put(vehicleId, normalizedCategory);
            liveJadeAgentsByType.put(vehicleId, "EmergencyVehicleAgent");
            controller.start();
            return true;
        } catch (Exception e) {
            priorityControllers.remove(vehicleId);
            priorityCategories.remove(vehicleId);
            liveJadeAgentsByType.remove(vehicleId);
            gui.removeVehicle(vehicleId);
            System.err.println("[FleetLifecycleManager] Erro ao criar EmergencyVehicleAgent " + vehicleId + ": " + e.getMessage());
            return false;
        }
    }

    private static Color resolvePriorityColor(String category) {
        if (category == null) return Color.WHITE;
        switch (category.toUpperCase(Locale.ROOT)) {
            case "FIRE_TRUCK":
            case "BOMBEIROS":
                return new Color(225, 45, 45);
            case "POLICE":
            case "POLICIA":
                return new Color(40, 75, 175);
            case "AMBULANCE":
            case "AMBULANCIA":
            default:
                return Color.WHITE;
        }
    }

    /**
     * Inicializa a frota padrão de referência da Fase 6.1 (50 veículos normais + 3 veículos prioritários).
     */
    public synchronized void initializeDefault3x3Fleet(AgentContainer container) {
        bindContainer(container);
        for (int i = 1; i <= DEFAULT_INITIAL_NORMAL_VEHICLES_3X3; i++) {
            String carId = String.format(Locale.US, "Carro_%02d", i);
            addNormalVehicle(carId);
        }
        addPriorityVehicle("Ambulancia_INEM_01", 0, "AMBULANCE", 3, true);
        addPriorityVehicle("Bombeiros_Sapadores_01", 2, "FIRE_TRUCK", 3, true);
        addPriorityVehicle("Viatura_Policia_01", 1, "POLICE", 2, true);
    }

    /**
     * Verifica rigorosamente a correspondência 1:1 entre os veículos gráficos presentes na GUI
     * e os agentes JADE de veículos geridos pelo sistema.
     */
    public synchronized boolean verifyOneToOneCorrespondence() {
        CitySimulationGUI gui = CitySimulationGUI.peekInstance();
        if (gui == null) {
            return false;
        }
        List<CitySimulationGUI.VisualVehicle> visualList = gui.getVisualVehiclesSnapshot();
        Set<String> visualNormalIds = new HashSet<>();
        Set<String> visualPriorityIds = new HashSet<>();

        for (CitySimulationGUI.VisualVehicle v : visualList) {
            if (v.isEmergency) {
                visualPriorityIds.add(v.id);
            } else {
                visualNormalIds.add(v.id);
            }
        }

        return visualNormalIds.equals(normalControllers.keySet())
                && visualPriorityIds.equals(priorityControllers.keySet());
    }

    /**
     * Devolve o total de agentes JADE de aplicação geridos (Semáforos + Coordenador + ML + Normais + Prioritários).
     */
    public synchronized int getTotalManagedApplicationAgentsCount() {
        return infrastructureControllers.size() + normalControllers.size() + priorityControllers.size();
    }
}

