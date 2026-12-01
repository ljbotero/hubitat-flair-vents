
// DAB v2 vent-dispatch fake-backed tests (Task 9.3; R6.11, R10.4, R15.1/15.2/
// R15.3, R21.3/21.4, R14.4).
//
// App-orchestration (non-pure) dispatch behavior exercised against lightweight
// fakes of the Hubitat surface (child devices, state/atomicState, async HTTP).
// Covers:
//   - group-level cooldown/anti-chatter: ONE decision per room-group governs all
//     its vents (R15.2); a floor-required open bypasses the cooldown (R6.2/R10.5);
//   - per-cycle batch limit caps ordinary moves while floor-required moves are
//     never throttled (R10.4 + R6.2);
//   - on a Flair command failure, a floor-required OPEN is retried toward
//     more-open (fail-open, R6.11);
//   - a commanded-but-unconfirmed CLOSE is NOT recorded as confirmed airflow, so
//     it is not treated as reduced airflow in the next allocation (R6.11);
//   - rate-limit compliance: dispatch routes through the concurrency throttle and
//     does NOT fire an HTTP request when the in-flight cap is reached (R21.3/21.4);
//   - credentials are never logged (R14.4).
//
// Run `./gradlew test --tests '*Dabv2Dispatch*'`.

import me.biocomp.hubitat_ci.util.CapturingLog
import me.biocomp.hubitat_ci.api.app_api.AppExecutor
import me.biocomp.hubitat_ci.api.common_api.ChildDeviceWrapper
import me.biocomp.hubitat_ci.app.HubitatAppSandbox
import me.biocomp.hubitat_ci.validation.Flags
import spock.lang.Specification

class Dabv2DispatchTest extends Specification {

  private static final String TOKEN = 'super-secret-flair-token-abc123'
  private static final String APP_FILE = Dabv2AppHarness.combinedAppText()
  private static final List VALIDATION_FLAGS = [
            Flags.DontValidateMetadata,
            Flags.DontValidatePreferences,
            Flags.DontValidateDefinition,
            Flags.DontRestrictGroovy,
            Flags.DontRequireParseMethodInDevice,
            Flags.AllowWritingToSettings,
            Flags.AllowReadingNonInputSettings
          ]

  private CapturingLog log
  private Map stateMap
  private Map atomicStateMap
  private Map<String, Object> devices
  // Captures runInMillis(...) scheduled by the production retry path. Captured at
  // the executor boundary (not via a script metaClass override) so the call is
  // intercepted regardless of the delay argument's runtime type (the bounded
  // backoff path passes a primitive `long`).
  private List scheduledMillis = []
  private List<Map> patches
  private List<Map> reads
  private long clock

  // A minimal fake vent: tracks its confirmed `percent-open` plus sendEvent calls.
  // Coerced to ChildDeviceWrapper so the sandbox's getChildDevice cast succeeds.
  private Object fakeVent(String dni, int percentOpen) {
    Map self = [:]
    self.dni = dni
    self.percentOpen = percentOpen
    self.getDeviceNetworkId = { -> self.dni }
    self.getLabel = { -> "Vent ${self.dni}".toString() }
    self.getId = { -> self.dni }
    self.hasAttribute = { Object... a -> a[0] == 'percent-open' }
    self.currentValue = { Object... a -> a[0] == 'percent-open' ? self.percentOpen : null }
    self.toString = { -> "FakeVent(${self.dni})".toString() }
    return self as ChildDeviceWrapper
  }

  private Object buildScript(Map userSettings = [:], Map state = [:], Map atomic = [:]) {
    log = new CapturingLog()
    stateMap = new LinkedHashMap(state)
    atomicStateMap = atomic
    scheduledMillis = []
    patches = []
    reads = []
    clock = 10_000_000L
    AppExecutor executorApi = Mock {
      _ * getState() >> stateMap
      _ * getAtomicState() >> atomicStateMap
      _ * getLog() >> log
      _ * now() >> { clock }
      _ * getChildDevice(_) >> { String id -> devices[id] }
      _ * asynchttpPatch(_, _, _) >> { String callback, Map params, Map data ->
        patches << data
      }
      _ * asynchttpGet(_, _, _) >> { String callback, Map params, Map data ->
        reads << data
      }
      _ * runInMillis(_, _, _) >> { d, String handler, Map opts ->
        scheduledMillis << [ms: d, handler: handler, data: opts?.data]
      }
    }
    def sandbox = new HubitatAppSandbox(APP_FILE)
    def script = sandbox.run('api': executorApi,
      'validationFlags': VALIDATION_FLAGS,
      'userSettingValues': ([debugLevel: 1, dabEnabled: true, controlStrategy: 'balance', safetyFloorPct: 40,
        thermostat1AdditionalStandardVents: 0] + userSettings))
    stateMap.flairAccessToken = TOKEN
    script.state = stateMap
    script.atomicState = atomicStateMap
    return script
  }

  // ---------------------------------------------------------------------------
  // Group-level cooldown / anti-chatter (R15.2, R10.4)
  // ---------------------------------------------------------------------------

  def "group cooldown holds an ordinary move and applies it to no vent in the group"() {
    setup:
    devices = ['g#v0': fakeVent('g#v0', 50), 'g#v1': fakeVent('g#v1', 50)]
    def script = buildScript()
    // Capture dispatched (ventId,target) pairs without real HTTP.
    def dispatched = []
    script.metaClass.patchVent = { dev, pct, Map extra = [:] -> dispatched << [dev.getDeviceNetworkId(), pct] }
    // A move recorded 1s ago for this group => still inside the 3-min cooldown.
    Long now = 10_000_000L
    script.atomicState.lastGroupMoveMs = ['room1': now - 1000L]
    def rooms = [[roomId: 'room1', ventIds: ['g#v0', 'g#v1'], currentOpen: 50.0d]]
    def zoneResult = [balancing: true, targets: ['room1': 70.0d], floorRequiredRooms: ([] as Set)]

    when:
    script.dispatchDabV2Targets(zoneResult, rooms)

    then: 'the whole group is held — neither vent is commanded'
    dispatched.isEmpty()
  }

  def "a floor-required open bypasses the group cooldown and moves every vent in the group"() {
    setup:
    devices = ['g#v0': fakeVent('g#v0', 30), 'g#v1': fakeVent('g#v1', 30)]
    def script = buildScript()
    def dispatched = []
    script.metaClass.patchVent = { dev, pct, Map extra = [:] -> dispatched << [dev.getDeviceNetworkId(), pct, extra.floorRequired] }
    Long now = 10_000_000L
    script.atomicState.lastGroupMoveMs = ['room1': now - 1000L]   // inside cooldown
    def rooms = [[roomId: 'room1', ventIds: ['g#v0', 'g#v1'], currentOpen: 30.0d]]
    def zoneResult = [balancing: true, targets: ['room1': 80.0d], floorRequiredRooms: (['room1'] as Set)]

    when:
    script.dispatchDabV2Targets(zoneResult, rooms)

    then: 'both grouped vents are commanded the identical target despite the cooldown'
    dispatched.size() == 2
    dispatched.collect { it[1] }.toSet() == [80] as Set
    dispatched.every { it[2] == true }   // flagged floor-required (fail-open aware)
  }

  // ---------------------------------------------------------------------------
  // Per-cycle batch limit (R10.4) — floor-required never throttled (R6.2)
  // ---------------------------------------------------------------------------

  def "batch limit caps ordinary group moves but never a floor-required move"() {
    setup:
    devices = ['a#v': fakeVent('a#v', 0), 'b#v': fakeVent('b#v', 0), 'c#v': fakeVent('c#v', 0)]
    def script = buildScript()
    def dispatched = []
    script.metaClass.patchVent = { dev, pct, Map extra = [:] -> dispatched << dev.getDeviceNetworkId() }
    Long now = 10_000_000L
    def rooms = [
      [roomId: 'a', ventIds: ['a#v'], currentOpen: 0.0d],
      [roomId: 'b', ventIds: ['b#v'], currentOpen: 0.0d],
      [roomId: 'c', ventIds: ['c#v'], currentOpen: 0.0d],
    ]
    // c is floor-required; a and b are ordinary moves; batch cap = 1 ordinary move.
    def zoneResult = [balancing: true,
                      targets: ['a': 40.0d, 'b': 60.0d, 'c': 90.0d],
                      floorRequiredRooms: (['c'] as Set)]

    when:
    script.dispatchDabV2Targets(zoneResult, rooms, [maxMovesPerCycle: 1])

    then: 'the floor-required move always dispatches'
    dispatched.contains('c#v')

    and: 'ordinary moves are capped to the batch limit (only one of a,b)'
    (dispatched.findAll { it == 'a#v' || it == 'b#v' }).size() == 1
  }

  // ---------------------------------------------------------------------------
  // Fail-open on command failure (R6.11)
  // ---------------------------------------------------------------------------

  def "a failed floor-required open is retried toward more-open"() {
    setup:
    devices = ['v0': fakeVent('v0', 20)]
    def script = buildScript()
    def retries = []
    script.metaClass.patchVentDevice = { dev, pct, Map extra = [:] -> retries << [dev.getDeviceNetworkId(), pct, extra] }
    // A timeout/unconfirmed result (null response) is the failure case (R6.11).
    def errResp = null

    when:
    script.handleVentPatch(errResp, [device: devices['v0'], targetOpen: 80, floorRequired: true, ventCommandSchema: 1])

    then: 'the floor-required open is re-issued (fail toward more-open)'
    retries.size() == 1
    retries[0][1] == 80
    retries[0][2].floorRequired == true
  }

  def "a failed (unconfirmed) close is NOT recorded as confirmed airflow"() {
    setup:
    def vent = fakeVent('v0', 70)
    devices = ['v0': vent]
    def script = buildScript()
    def events = []
    script.metaClass.safeSendEvent = { dev, Map ev -> events << ev }
    def errResp = null   // timeout / unconfirmed close

    when: 'a commanded close to 10% fails / is unconfirmed'
    script.handleVentPatch(errResp, [device: vent, targetOpen: 10, floorRequired: false])

    then: 'confirmed percent-open is never updated to the unconfirmed close value'
    events.findAll { it.name == 'percent-open' }.isEmpty()
    vent.currentValue('percent-open') == 70   // still the last CONFIRMED (more-open) value
  }

  // ---------------------------------------------------------------------------
  // Rate-limit compliance (R21.3/21.4)
  // ---------------------------------------------------------------------------

  def "dispatch does not fire an HTTP request when the in-flight cap is reached"() {
    setup:
    def vent = fakeVent('v0', 0)
    devices = ['v0': vent]
    def script = buildScript([:], [:], [activeRequests: 8])   // 8 == MAX_CONCURRENT_REQUESTS

    when: 'a vent command is issued while at the concurrency cap'
    script.patchVent(vent, 80)
    script.applyManualVentCommand(scheduledMillis.first().data)

    then: 'no HTTP PATCH is fired; the request is deferred instead (no 429 storm)'
    patches.empty
    scheduledMillis*.handler == ['applyManualVentCommand', 'retryPatchDataAsyncWrapper']
  }

  // ---------------------------------------------------------------------------
  // Credentials are never logged (R14.4)
  // ---------------------------------------------------------------------------

  def "dispatch never logs Flair credentials"() {
    setup:
    devices = ['g#v0': fakeVent('g#v0', 0), 'g#v1': fakeVent('g#v1', 0)]
    def script = buildScript()
    def rooms = [[roomId: 'room1', ventIds: ['g#v0', 'g#v1'], currentOpen: 0.0d]]
    def zoneResult = [balancing: true, targets: ['room1': 80.0d], floorRequiredRooms: (['room1'] as Set)]

    when:
    script.dispatchDabV2Targets(zoneResult, rooms)

    then: 'no log record contains the access token or an Authorization/Bearer header'
    log.records.every { rec ->
      String msg = rec[1]?.toString() ?: ''
      !msg.contains(TOKEN) && !msg.contains('Bearer') && !msg.toLowerCase().contains('authorization')
    }
  }
  private static Map dispatchContext() {
    return [strategy: 'balance', scope: 'flat', generation: 1L, owner: 1L, cycleId: 8L,
      action: 'cooling', setpointC: 20.0G]
  }

  private Object liveDispatchScript(Map openings, Map thermostat) {
    devices = openings.collectEntries { dni, open -> [dni, fakeVent(dni, open as int)] }
    Map ventsByRoom = openings.collectEntries { dni, open -> [dni, [dni]] }
    Map known = openings.collectEntries { dni, open -> [dni, [open: open]] }
    def script = buildScript([thermostat1: thermostat, thermostat1TempUnit: '1'], [:],
      [dabV2ConfigGeneration: 1L, dabV2WorkId: 1L, ventsByRoomId: ventsByRoom, dabV2VentFlow: known,
       dabV2Cycle: [cycleId: 8L, mode: 'cooling', lastActiveMode: 'cooling'],
       dabV2Sequence: [owner: 1L, generation: 1L, heartbeat: 10_000_000L]])
    return script
  }

  private static Map thermostat(String action = 'cooling') {
    Map values = [thermostatOperatingState: action, coolingSetpoint: 20.7G]
    return [values: values, currentValue: { String name -> values[name] }]
  }

  private static Map okResponse(Map attributes) {
    return [hasProperty: { String key -> false }, getStatus: { -> 200 },
      getJson: { -> [data: [attributes: attributes]] }]
  }

  def 'vent sample timestamps use explicit offsets and truncate fractions to milliseconds'() {
    given:
    def script = buildScript()
    Map stamps = [
      '1970-01-01T00:00:00Z': 0L,
      '1970-01-01T05:30:00.1+05:30': 100L,
      '1969-12-31T19:00:00.123-05:00': 123L,
      '1970-01-01T00:00:00.575847+00:00': 575L,
      '1970-01-01T00:00:00.123999999Z': 123L,
      '1970-02-30T00:00:00Z': null,
      '1970-01-01T18:01:00+18:01': null,
      '1970-01-01T00:00:00Zextra': null,
      '1970-01-01T00:00:00.1234567890Z': null,
      '1970-01-01T00:00:00': null
    ]

    expect:
    stamps.collectEntries { stamp, expected -> [stamp, script.dabV2VentSampleTime(stamp)] } == stamps
  }

  def 'a first vent sample older than the freshness bound is rejected'() {
    given:
    def script = liveDispatchScript([a: 0], thermostat())
    script.requestDabV2VentReadback('a')
    Map read = reads.last()

    when:
    boolean accepted = script.acceptDabV2VentReadback('a', [
      'percent-open': 100,
      'created-at': java.time.Instant.ofEpochMilli(clock - 120_001L).toString()
    ], read.airflowReadToken)

    then:
    !accepted
    atomicStateMap.dabV2VentFlow.a.sampledAt == null
    atomicStateMap.dabV2VentFlow.a.open == 0
  }

  def 'a cached vent sample that ages out cannot authorize a later safety close'() {
    given:
    def script = liveDispatchScript([a: 100, b: 0], thermostat())
    atomicStateMap.dabV2VentFlow.a.sampledAt = clock
    atomicStateMap.dabV2VentFlow.b.sampledAt = clock + 120_001L
    atomicStateMap.dabV2VentFlow.b.open = 0
    atomicStateMap.dabV2VentFlow.a.open = 100
    clock += 120_001L

    when:
    boolean allowed = script.dabV2ClosureAllowed(dispatchContext(), 'a', 0G)

    then:
    !allowed
    reads*.ventId.contains('a')
    script.dabV2CreditedAperture('a') == 0G
  }

  def 'an expired equal-valued sample cannot suppress a safety opening'() {
    given:
    def script = liveDispatchScript([a: 100], thermostat())
    Map flow = atomicStateMap.dabV2VentFlow.a
    flow.sampledAt = clock - 120_001L
    flow.expectedTarget = 100
    flow.lastWriteAt = clock - 180_000L
    flow.upper = 100
    atomicStateMap.dabV2VentIntents = [a: [id: 99L, pending: true]]
    Map context = dispatchContext() + [intentId: 99L]

    when:
    boolean submitted = script.patchVentDevice(devices.a, 100, [
      automation: context, floorRequired: true
    ])

    then:
    submitted
    patches*.targetOpen == [100]
    patches.first().floorRequired
  }

  def 'a grouped safety opening reaches the closed member without lowering the wider member'() {
    given:
    def script = liveDispatchScript([a: 100, b: 0], thermostat())
    atomicStateMap.dabV2VentFlow.a.sampledAt = clock
    atomicStateMap.ventsByRoomId = [room: ['a', 'b']]
    def rooms = [[roomId: 'room', ventIds: ['a', 'b']]]

    when:
    script.dispatchDabV2Targets([balancing: true, dispatchContext: dispatchContext(), cycleId: 8L,
      safetyOnly: true, targets: [room: target], floorRequiredRooms: ['room'] as Set], rooms)

    then:
    patches.collect { [it.device.getDeviceNetworkId(), it.targetOpen, it.floorRequired] } == [['b', target, true]]

    where:
    target << [80, 100]
  }

  def 'dependent closes wait for a fresh vent sensor sample rather than PATCH acknowledgment'() {
    given:
    def script = liveDispatchScript([a: 100, b: 0], thermostat())
    atomicStateMap.dabV2VentFlow.a.sampledAt = clock
    script.metaClass.safeSendEvent = { dev, Map ev -> }
    List rooms = [[roomId: 'a', ventIds: ['a']], [roomId: 'b', ventIds: ['b']]]
    Map result = [balancing: true, dispatchContext: dispatchContext(), cycleId: 8L, targets: [a: 0, b: 100]]

    when:
    script.dispatchDabV2Targets(result, rooms, [cooldownMs: 0L])
    script.handleVentPatch(okResponse(['percent-open': 100]), patches.first())

    then:
    patches.every { it.device.getDeviceNetworkId() == 'b' }
    atomicStateMap.dabV2VentFlow.b.open == 0
    reads.first().ventId == 'b'

    when:
    def read = reads.first()
    script.handleDabV2VentReadback(okResponse(['percent-open': 100,
      'created-at': java.time.Instant.ofEpochMilli(clock - 1L).toString()]), read)

    then:
    atomicStateMap.dabV2VentFlow.b.open == 0

    when:
    clock += 60_000L
    atomicStateMap.dabV2Sequence.heartbeat = clock
    script.getDataAsync('/api/vents/b/current-reading', 'handleDabV2VentReadback', [ventId: 'b'])
    def stamp = java.time.Instant.ofEpochMilli(clock).atOffset(java.time.ZoneOffset.ofHours(-5))
    String sampledAt = stamp.format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSSXXX"))
    script.handleDabV2VentReadback(okResponse(['percent-open': 100,
      'created-at': sampledAt]), reads.last())
    script.dispatchDabV2Targets(result, rooms, [cooldownMs: 0L])

    then:
    patches.collect { [it.device.getDeviceNetworkId(), it.targetOpen] } == [['b', 100], ['a', 0]]
  }

  def 'an idle transition invalidates a queued active command before the coalesced reevaluation'() {
    given:
    def t = thermostat()
    def script = liveDispatchScript([a: 100, b: 100], t)
    atomicStateMap.dabV2VentFlow.a.sampledAt = clock
    atomicStateMap.activeRequests = 8
    List rooms = [[roomId: 'a', ventIds: ['a']], [roomId: 'b', ventIds: ['b']]]
    Map result = [balancing: true, dispatchContext: dispatchContext(), cycleId: 8L, targets: [a: 0, b: 100]]

    when:
    script.dispatchDabV2Targets(result, rooms, [cooldownMs: 0L])
    Map queued = scheduledMillis.find { it.handler == 'retryPatchDataAsyncWrapper' }.data
    t.values.thermostatOperatingState = 'idle'
    atomicStateMap.activeRequests = 0
    script.retryPatchDataAsyncWrapper(queued)

    then:
    patches.empty
  }

  def 'a confirmed reopening releases its prior close reservation after settling'() {
    given:
    def script = liveDispatchScript([a: 100, b: 100], thermostat())
    atomicStateMap.dabV2VentFlow.a.sampledAt = clock
    atomicStateMap.dabV2VentFlow.b.sampledAt = clock
    script.metaClass.safeSendEvent = { dev, Map ev -> }
    List rooms = [[roomId: 'a', ventIds: ['a']], [roomId: 'b', ventIds: ['b']]]
    Map result = [balancing: true, dispatchContext: dispatchContext(), cycleId: 8L, targets: [a: 100, b: 0]]
    script.patchVent(devices.a, 0)
    script.applyManualVentCommand(scheduledMillis.find { it.handler == 'applyManualVentCommand' }.data)
    script.handleVentPatch(okResponse(['percent-open': 0]), patches.last())
    clock += 6_000L
    script.patchVent(devices.a, 100)
    script.applyManualVentCommand(scheduledMillis.findAll { it.handler == 'applyManualVentCommand' }.last().data)
    assert patches*.targetOpen == [0, 100]
    script.handleVentPatch(okResponse(['percent-open': 100]), patches.last())

    when:
    clock += 59_000L
    atomicStateMap.dabV2Sequence.heartbeat = clock
    script.handleDabV2VentReadback(okResponse(['percent-open': 100,
      'created-at': java.time.Instant.ofEpochMilli(clock).toString()]), reads.last())
    script.dispatchDabV2Targets(result, rooms, [cooldownMs: 0L])

    then:
    atomicStateMap.dabV2VentFlow.a.hold == 0
    patches*.targetOpen == [0, 100]

    when:
    clock += 1_000L
    script.getDataAsync('/api/vents/a/current-reading', 'handleDabV2VentReadback', [ventId: 'a'])
    script.handleDabV2VentReadback(okResponse(['percent-open': 100,
      'created-at': java.time.Instant.ofEpochMilli(clock).toString()]), reads.last())
    script.dispatchDabV2Targets(result, rooms, [cooldownMs: 0L])

    then:
    atomicStateMap.dabV2VentFlow.a.hold == null
    patches.collect { [it.device.getDeviceNetworkId(), it.targetOpen] } == [['a', 0], ['a', 100], ['b', 0]]
  }

  def 'a manual close reserves the affected airflow before another vent can auto close'() {
    given:
    def script = liveDispatchScript([a: 100, b: 100, c: 100], thermostat())
    List rooms = [[roomId: 'a', ventIds: ['a']], [roomId: 'b', ventIds: ['b']], [roomId: 'c', ventIds: ['c']]]
    Map result = [balancing: true, dispatchContext: dispatchContext(), cycleId: 8L, targets: [a: 0, b: 0, c: 100]]

    when:
    script.patchVent(devices.a, 0)

    then: 'a driver call only hands off a serializable command to the app scheduler'
    patches.empty
    atomicStateMap.dabV2VentFlow.a.hold == null
    scheduledMillis.size() == 1
    scheduledMillis.first().handler == 'applyManualVentCommand'
    scheduledMillis.first().data == [deviceId: 'a', targetOpen: 0]

    when: 'the serialized app callback reserves and submits the manual command'
    script.applyManualVentCommand(scheduledMillis.first().data)
    script.dispatchDabV2Targets(result, rooms, [cooldownMs: 0L])

    then:
    patches.collect { [it.device.getDeviceNetworkId(), it.targetOpen] }.contains(['a', 0])
    !patches.collect { [it.device.getDeviceNetworkId(), it.targetOpen] }.contains(['b', 0])
    atomicStateMap.dabV2VentFlow.a.hold == 0
  }

  def 'a lost write callback does not strand the same safety opening on later evaluations'() {
    given:
    def script = liveDispatchScript([a: 0], thermostat())
    List rooms = [[roomId: 'a', ventIds: ['a']]]
    Map result = [balancing: true, dispatchContext: dispatchContext(), cycleId: 8L,
      safetyOnly: true, targets: [a: 100], floorRequiredRooms: ['a'] as Set]

    when:
    script.dispatchDabV2Targets(result, rooms)
    clock += 11_000L
    atomicStateMap.dabV2Sequence.heartbeat = clock
    script.dispatchDabV2Targets(result, rooms)

    then:
    patches*.targetOpen == [100, 100]
    patches[0].automation.intentId != patches[1].automation.intentId
  }

}
