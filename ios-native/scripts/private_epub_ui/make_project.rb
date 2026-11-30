#!/usr/bin/env ruby
require 'xcodeproj'
root, bundle_id = ARGV
project_path = File.join(root, 'InkflowNative.xcodeproj')
project = Xcodeproj::Project.open(project_path)
app = project.targets.find { |target| target.name == 'InkflowNative' }
seed = project.targets.find { |target| target.name == 'InkflowNativeTests' }
seed.source_build_phase.files.to_a.each(&:remove_from_project)
['SeedTests.swift', 'TextPageLayoutTests.swift'].each do |name|
  seed.source_build_phase.add_file_reference(project.main_group.new_file(name))
end
ui = project.new_target(:ui_test_bundle, 'PrivateEPUBUITests', :ios, '17.0')
ui.add_dependency(app)
ui.source_build_phase.add_file_reference(project.main_group.new_file('UITests.swift'))
[app, seed, ui].each do |target|
  target.build_configurations.each do |config|
    suffix = target == app ? '' : target == seed ? '.seed' : '.ui'
    config.build_settings.merge!({
      'PRODUCT_BUNDLE_IDENTIFIER' => bundle_id + suffix,
      'SWIFT_VERSION' => '5.0', 'TARGETED_DEVICE_FAMILY' => '1,2',
      'GENERATE_INFOPLIST_FILE' => 'YES', 'CODE_SIGNING_ALLOWED' => 'NO',
      'IPHONEOS_DEPLOYMENT_TARGET' => '17.0'
    })
    config.build_settings['TEST_TARGET_NAME'] = app.name if target == ui
  end
end
project.save
scheme = Xcodeproj::XCScheme.new
scheme.add_build_target(app)
scheme.add_test_target(seed)
scheme.add_test_target(ui)
scheme.set_launch_target(app)
scheme.test_action.build_configuration = 'Debug'
scheme.save_as(project_path, 'PrivateEPUB', true)
