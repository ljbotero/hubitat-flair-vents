// Per-Zone Thermostat Resolution Tests
//
// A zone takes its setpoint from the master thermostat (`thermostat1`) unless a
// thermostat is selected for that zone (`zoneThermostat_<zoneId>`), in which
// case it takes it from the zone's thermostat.
//
// Run `./gradlew test --tests '*ZoneThermostat*'`.

import me.biocomp.hubitat_ci.util.CapturingLog
import me.biocomp.hubitat_ci.api.app_api.AppExecutor
import me.biocomp.hubitat_ci.api.common_api.ChildDeviceWrapper
import me.biocomp.hubitat_ci.app.HubitatAppSandbox
import me.biocomp.hubitat_ci.validation.Flags
import spock.lang.Specification
import spock.lang.Unroll

class ZoneThermostatSetpointSpec extends Specification {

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

  private List devices = []
  private List evaluated = []

  private Object fakeVent(String dni) {
    Map self = [:]
    self.getDeviceNetworkId = { -> dni }
    self.getId = { -> dni }
    self.hasAttribute = { Object... a -> a[0] == 'percent-open' }
    self.currentValue = { Object... a -> null }
    return self as ChildDeviceWrapper
  }

  // Celsius thermostat, so expected values are setpoint -/+ the 0.7 offset.
  private Map fakeThermostat(Number cooling, Number heating, String operatingState) {
    Map attrs = [coolingSetpoint: cooling, heatingSetpoint: heating,
                 thermostatOperatingState: operatingState, thermostatFanMode: 'auto']
    return [currentValue: { String name -> attrs[name] }]
  }

  // Builds the app and records what each zone evaluation is handed. Room-data
  // gathering, allocation, and dispatch are stubbed: only the thermostat that
  // feeds the evaluation is under test.
  private Object buildScript(Map userSettings, Map zones) {
    Map stateMap = [zones: zones]
    Map atomicStateMap = [ventsByRoomId: ['room-1': ['vent-1'], 'room-2': ['vent-2']]]
    devices = [fakeVent('vent-1'), fakeVent('vent-2')]
    CapturingLog log = new CapturingLog()
    AppExecutor executorApi = Mock {
      _ * getState() >> stateMap
      _ * getAtomicState() >> atomicStateMap
      _ * getLog() >> log
      _ * getChildDevices() >> devices
      _ * getChildDevice(_) >> { String id -> devices.find { it.getDeviceNetworkId() == id } }
    }
    def script = new HubitatAppSandbox(APP_FILE).run('api': executorApi,
      'validationFlags': VALIDATION_FLAGS,
      'userSettingValues': ([debugLevel: 0, dabEnabled: true, thermostat1TempUnit: '1'] + userSettings))
    script.state = stateMap
    script.atomicState = atomicStateMap
    script.metaClass.gatherDabV2ZoneRoomData = { Map vents, String mode -> [[roomId: vents.keySet().first()]] }
    script.metaClass.buildDabV2ContextInputs = { -> [:] }
    script.metaClass.getDabV2ZoneConfig = { String zoneId -> [:] }
    script.metaClass.evaluateDabV2Zone = { List rooms, BigDecimal sp, Object action, Map cfg, Map ctx, Map prev ->
      evaluated << [room: rooms[0].roomId, setpoint: sp, action: action?.toString()]
      return [cycleId: 1, mode: 'cooling']
    }
    script.metaClass.withDabV2EvalGuard = { seq, Closure body -> body() }
    script.metaClass.dispatchDabV2Targets = { Map result, List rooms -> }
    script.metaClass.publishDabV2Diagnostics = { Map result, List rooms, model, BigDecimal sp -> }
    return script
  }

  private static Map twoZones() {
    return [
      'default': [assignedVentIds: ['vent-1'], assignedPuckIds: []],
      'upstairs': [assignedVentIds: ['vent-2'], assignedPuckIds: []]
    ]
  }

  private Map evaluationFor(String roomId) {
    return evaluated.find { it.room == roomId }
  }

  def 'a zone with its own thermostat uses its setpoint; a zone without one uses the master'() {
    setup:
    def script = buildScript([
      thermostat1: fakeThermostat(24, 20, 'cooling'),
      zoneThermostat_upstairs: fakeThermostat(22, 18, 'cooling')
    ], twoZones())

    when:
    script.runDabV2ZonedEvaluate()

    then: 'the default zone follows the master'
    evaluationFor('room-1').setpoint == 23.3G

    and: 'the upstairs zone follows its own thermostat'
    evaluationFor('room-2').setpoint == 21.3G
  }

  def 'the conditioning action and setpoint direction come from the same zone thermostat'() {
    setup: 'master cooling, zone thermostat heating'
    def script = buildScript([
      thermostat1: fakeThermostat(24, 20, 'cooling'),
      zoneThermostat_upstairs: fakeThermostat(22, 18, 'heating')
    ], twoZones())

    when:
    script.runDabV2ZonedEvaluate()

    then:
    evaluationFor('room-2').action == 'heating'
    evaluationFor('room-2').setpoint == 18.7G
  }

  def 'with no zone thermostats selected every zone uses the master'() {
    setup:
    def script = buildScript([thermostat1: fakeThermostat(24, 20, 'cooling')], twoZones())

    when:
    script.runDabV2ZonedEvaluate()

    then:
    evaluated.size() == 2
    evaluated.every { it.setpoint == 23.3G }
  }

  def 'a stale thermostat snapshot in zone state does not override the master'() {
    setup:
    Map zones = twoZones()
    zones.upstairs.thermostat = fakeThermostat(30, 10, 'cooling')
    def script = buildScript([thermostat1: fakeThermostat(24, 20, 'cooling')], zones)

    when:
    script.runDabV2ZonedEvaluate()

    then:
    evaluationFor('room-2').setpoint == 23.3G
  }

  def 'an idle zone takes its setpoint from its last conditioning direction'() {
    given:
    Map zones = twoZones()
    zones.upstairs.dabV2Cycle = [lastActiveMode: 'heating']
    def script = buildScript([
      thermostat1: fakeThermostat(24, 20, 'cooling'),
      zoneThermostat_upstairs: fakeThermostat(22, 18, 'idle')
    ], zones)

    when:
    script.runDabV2ZonedEvaluate()

    then:
    evaluationFor('room-2').action == 'idle'
    evaluationFor('room-2').setpoint == 18.7G
  }

  @Unroll
  def 'single default zone (flat path) uses #expectedSource'() {
    setup:
    Map settingsMap = [thermostat1: fakeThermostat(24, 20, 'cooling')]
    if (selected) { settingsMap.zoneThermostat_default = fakeThermostat(22, 18, 'cooling') }
    def script = buildScript(settingsMap, ['default': [assignedVentIds: ['vent-1'], assignedPuckIds: []]])

    when:
    script.runDabV2BalanceEvaluate()

    then:
    evaluated*.setpoint == [expected]

    where:
    selected | expected | expectedSource
    true     | 23.3G - 2 | 'the default zone thermostat when selected'
    false    | 23.3G    | 'the master when none is selected'
  }
}
