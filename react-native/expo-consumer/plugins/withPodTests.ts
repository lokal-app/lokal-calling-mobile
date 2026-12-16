import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { withDangerousMod, type ConfigPlugin } from 'expo/config-plugins.js';

const MARK = '# Lokal pod tests:';

/**
 * With LOKAL_POD_TESTS=1, `pod install` adds the test specs of the Lokal pods only, such as Core's JsQuestions tests,
 * for the simulator. Expo's own `includeTests` would add every Expo module's tests too, and Expo's need a pod npm
 * doesn't ship.
 */
export const POD_TESTS = `${MARK} \`LOKAL_POD_TESTS=1 pod install\` adds the Lokal pods' test targets.
if ENV['LOKAL_POD_TESTS'] == '1'
  Pod::Podfile.prepend(Module.new do
    def pod(name, *requirements)
      if ['LokalReactNativeCore'].include?(name)
        options = requirements.last.is_a?(Hash) ? requirements.pop : {}
        requirements << options.merge(testspecs: ['Tests'])
      end
      super(name, *requirements)
    end
  end)
  # The app's Kotlin framework carries the Agora provider, and the tests never touch it: link Agora weakly, as the
  # SDK's own iOS tests do. Agora comes from Swift packages, which Xcode puts beside the build's products.
  post_integrate do |installer|
    agora = '$(BUILD_DIR)/../../SourcePackages/artifacts'
    slice = 'ios-arm64_x86_64-simulator'
    installer.pods_project.targets.select { |target| target.name.end_with?('-Unit-Tests') }.each do |target|
      target.build_configurations.each do |config|
        config.build_settings['OTHER_LDFLAGS'] = ['$(inherited)',
          "-F#{agora}/agoraaudio_ios/AgoraRtcKit/AgoraRtcKit.xcframework/#{slice}",
          "-F#{agora}/agorartm_ios/AgoraRtmKit/AgoraRtmKit.xcframework/#{slice}",
          '-weak_framework', 'AgoraRtcKit', '-weak_framework', 'AgoraRtmKit']
      end
    end
    installer.pods_project.save
  end
end`;

/** Puts the switch before `use_expo_modules!`, once. */
export function withPodTestsSwitch(podfile: string): string {
  if (podfile.includes(MARK)) return podfile;
  const line = /^(\s*)use_expo_modules!.*$/m.exec(podfile);
  if (!line) throw new Error('The Podfile has no use_expo_modules! line to add the test switch before.');
  const indent = line[1];
  const block = POD_TESTS.split('\n').map((it) => indent + it).join('\n');
  return podfile.replace(line[0], `${block}\n${indent}use_expo_modules!`);
}

const withPodTests: ConfigPlugin = (config) => withDangerousMod(config, ['ios', (config) => {
  const path = join(config.modRequest.platformProjectRoot, 'Podfile');
  writeFileSync(path, withPodTestsSwitch(readFileSync(path, 'utf8')));
  return config;
}]);

export default withPodTests;
