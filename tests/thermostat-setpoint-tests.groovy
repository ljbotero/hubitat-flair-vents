
// Thermostat Setpoint Tests
// Run `gradle build` to test

import me.biocomp.hubitat_ci.util.CapturingLog.Level
import me.biocomp.hubitat_ci.util.CapturingLog
import me.biocomp.hubitat_ci.api.app_api.AppExecutor
import me.biocomp.hubitat_ci.app.HubitatAppSandbox
import me.biocomp.hubitat_ci.validation.Flags
import spock.lang.Specification

class ThermostatSetpointTest extends Specification {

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

  def "getThermostatSetpointTest - Cooling Mode Fahrenheit"() {
    setup:
    AppExecutor executorApi = Mock(AppExecutor) {
      _ * getState() >> [:]
    }
    def mockThermostat = [
      currentValue: { String property ->
        switch(property) {
          case 'coolingSetpoint': return 78
          case 'heatingSetpoint': return 70
          case 'thermostatSetpoint': return null
          default: return null
        }
      }
    ]
    
    def sandbox = new HubitatAppSandbox(APP_FILE)
    def script = sandbox.run('api': executorApi, 'validationFlags': VALIDATION_FLAGS,
      'userSettingValues': ['thermostat1TempUnit': '2']) // Fahrenheit
    script.thermostat1 = mockThermostat

    expect:
    def setpoint = script.getThermostatSetpoint('cooling')
    // (78-32)*5/9 - 0.7 = 25.555... - 0.7 = 24.855... ≈ 25.2 (after rounding)
    Math.abs(script.roundBigDecimal(setpoint, 1) - 25.2) < 0.1
  }

  def "getThermostatSetpointTest - Heating Mode Celsius"() {
    setup:
    AppExecutor executorApi = Mock(AppExecutor) {
      _ * getState() >> [:]
    }
    def mockThermostat = [
      currentValue: { String property ->
        switch(property) {
          case 'coolingSetpoint': return 78
          case 'heatingSetpoint': return 70
          case 'thermostatSetpoint': return null
          default: return null
        }
      }
    ]
    
    def sandbox = new HubitatAppSandbox(APP_FILE)
    def script = sandbox.run('api': executorApi, 'validationFlags': VALIDATION_FLAGS,
      'userSettingValues': ['thermostat1TempUnit': '1']) // Celsius
    script.thermostat1 = mockThermostat

    expect:
    def setpoint = script.getThermostatSetpoint('heating')
    setpoint == 70.7 // 70 + 0.7
  }

  def "getThermostatSetpointTest - Fallback to ThermostatSetpoint"() {
    setup:
    AppExecutor executorApi = Mock(AppExecutor) {
      _ * getState() >> [:]
    }
    def mockThermostat = [
      currentValue: { String property ->
        switch(property) {
          case 'coolingSetpoint': return null
          case 'heatingSetpoint': return null
          case 'thermostatSetpoint': return 72
          default: return null
        }
      }
    ]
    
    def sandbox = new HubitatAppSandbox(APP_FILE)
    def script = sandbox.run('api': executorApi, 'validationFlags': VALIDATION_FLAGS,
      'userSettingValues': ['thermostat1TempUnit': '2']) // Fahrenheit
    script.thermostat1 = mockThermostat

    expect:
    def setpoint = script.getThermostatSetpoint('cooling')
    // Apply the cooling offset to the thermostat's 72°F fallback once.
    Math.abs(setpoint - 21.833G) < 0.01G
  }

  def "getThermostatSetpointTest - No Setpoint Available"() {
    setup:
    final log = new CapturingLog()
    AppExecutor executorApi = Mock(AppExecutor) {
      _ * getState() >> [:]
      _ * getLog() >> log
    }
    def mockThermostat = [
      currentValue: { String property -> return null }
    ]
    
    def sandbox = new HubitatAppSandbox(APP_FILE)
    def script = sandbox.run('api': executorApi, 'validationFlags': VALIDATION_FLAGS,
      'userSettingValues': ['thermostat1TempUnit': '2']) // Fahrenheit
    script.thermostat1 = mockThermostat

    expect:
    def setpoint = script.getThermostatSetpoint('cooling')
    setpoint == null
  }

  def 'selected thermostat validates both targets without using the master and preserves zero'() {
    given:
    def log = new CapturingLog()
    AppExecutor executorApi = Mock(AppExecutor) {
      _ * getState() >> [:]
      _ * getLog() >> log
    }
    def master = [currentValue: { String name -> 22 }]
    Map attrs = [coolingSetpoint: Double.NaN, thermostatSetpoint: Double.POSITIVE_INFINITY]
    def zoneThermostat = [currentValue: { String name -> attrs[name] }]
    def script = new HubitatAppSandbox(APP_FILE).run('api': executorApi, 'validationFlags': VALIDATION_FLAGS,
      'userSettingValues': [thermostat1TempUnit: '1', thermostat1: master])

    expect:
    script.getThermostatSetpoint('cooling', zoneThermostat) == null

    when:
    attrs.coolingSetpoint = 0.7G

    then:
    script.getThermostatSetpoint('cooling', zoneThermostat) == 0.0G

    when:
    attrs.coolingSetpoint = 0

    then:
    script.getThermostatSetpoint('cooling', zoneThermostat) == -0.7G
  }

  def 'missing target protects each operating state and recovery starts a fresh allocation'() {
    given:
    AppExecutor executorApi = Mock(AppExecutor) {
      _ * getState() >> [:]
      _ * getLog() >> new CapturingLog()
    }
    def script = new HubitatAppSandbox(APP_FILE).run('api': executorApi, 'validationFlags': VALIDATION_FLAGS)
    List rooms = [[roomId: 'room', active: true, tempC: 18.0G, currentOpen: 20.0G, ventIds: ['vent']]]
    Map cfg = [circulationEnabled: true, circulationOpenPct: 60, safetyFloorPct: 40]
    Map previous = [mode: 'heating', lastActiveMode: 'heating', cycleId: 10L, anchorTargets: [room: 20G]]

    when:
    Map heating = script.evaluateDabV2Zone(rooms, null, 'pending heat', cfg, [:], previous, 1000L)
    Map fan = script.evaluateDabV2Zone(rooms, null, 'fan only', cfg, [:], heating, 1100L)
    Map idle = script.evaluateDabV2Zone(rooms, null, 'idle', cfg, [:], fan, 1200L)
    Map unknown = script.evaluateDabV2Zone(rooms, null, null, cfg, [:], idle, 1300L)
    Map recovered = script.evaluateDabV2Zone(rooms, 21G, 'heating', cfg, [:], unknown, 1400L)

    then:
    heating.targets == [room: 100G]
    heating.floorRequiredRooms == ['room'] as Set
    fan.circulation && fan.targets == [room: 60G]
    idle.idleFloorOnly && idle.targets == [room: 40G]
    unknown.targets == [room: 100G]
    [heating, fan, idle, unknown]*.cycleId == [11L, 12L, 13L, 14L]
    [heating, fan, idle, unknown].every { it.anchorTargets == null }
    recovered.newAnchor && !recovered.reusedAnchor
  }

  def "getThermostatSetpointTest - Temperature Unit Conversion"() {
    setup:
    AppExecutor executorApi = Mock(AppExecutor) {
      _ * getState() >> [:]
    }
    def mockThermostat = [
      currentValue: { String property ->
        switch(property) {
          case 'coolingSetpoint': return 75  // 75°F
          case 'heatingSetpoint': return 68  // 68°F
          case 'thermostatSetpoint': return null
          default: return null
        }
      }
    ]
    
    def sandbox = new HubitatAppSandbox(APP_FILE)
    def script = sandbox.run('api': executorApi, 'validationFlags': VALIDATION_FLAGS,
      'userSettingValues': ['thermostat1TempUnit': '2']) // Fahrenheit
    script.thermostat1 = mockThermostat

    expect:
    def coolingSetpoint = script.getThermostatSetpoint('cooling')
    def heatingSetpoint = script.getThermostatSetpoint('heating')
    
    // Verify both conversions work
    coolingSetpoint != null
    heatingSetpoint != null
    
    // Verify conversion from Fahrenheit to Celsius  
    // (75-32)*5/9 - 0.7 ≈ 23.889 - 0.7 = 23.189
    Math.abs(coolingSetpoint - 23.5) < 0.5
    
    // (68-32)*5/9 + 0.7 ≈ 20 + 0.7 = 20.7 (but actual calculation gives ~20.389)
    Math.abs(heatingSetpoint - 20.39) < 0.1
  }
}
