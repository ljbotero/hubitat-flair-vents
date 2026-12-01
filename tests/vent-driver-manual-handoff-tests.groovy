import me.biocomp.hubitat_ci.api.common_api.DeviceWrapper
import me.biocomp.hubitat_ci.api.device_api.DeviceExecutor
import me.biocomp.hubitat_ci.device.HubitatDeviceSandbox
import me.biocomp.hubitat_ci.util.CapturingLog
import me.biocomp.hubitat_ci.validation.Flags
import spock.lang.Specification

// The companion Dabv2DispatchTest exercises the real parent callback and
// reservation. This test covers the driver-to-parent boundary itself.
class VentDriverManualHandoffSpec extends Specification {
  def 'setLevel forwards the same child and requested target to the parent'() {
    given:
    def calls = []
    def parent = [patchVent: { device, level -> calls << [device, level] }]
    DeviceWrapper device = Mock()
    def api = Mock(DeviceExecutor) {
      _ * getParent() >> parent
      _ * getDevice() >> device
      _ * getLog() >> new CapturingLog()
      _ * getState() >> [:]
    }
    // hubitat_ci 0.17 rejects Hubitat's ENUM command metadata; remove only
    // those unrelated declarations in this harness, keeping setLevel intact.
    String driverSource = new File('src/hubitat-flair-vents-driver.groovy').text
      .readLines().findAll { !it.trim().startsWith("command 'setRoom") }.join('\n')
    def script = new HubitatDeviceSandbox(driverSource).run(
      api: api, validationFlags: [Flags.DontValidateMetadata, Flags.DontValidatePreferences,
        Flags.DontValidateDefinition, Flags.DontRestrictGroovy, Flags.DontRequireParseMethodInDevice,
        Flags.AllowWritingToSettings, Flags.AllowReadingNonInputSettings])

    when:
    script.setLevel(0)
    script.setLevel(80)

    then:
    calls == [[device, 0], [device, 80]]
  }
}
