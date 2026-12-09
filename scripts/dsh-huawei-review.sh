#!/bin/bash
# Run DeepSeek Harness headless with the Huawei model saved in the desktop app.
set -eu
umask 077
if [[ $# -ne 1 || ${1:-} != '-' ]]; then
    printf '%s\n' 'Usage: dsh-huawei-review.sh - (read the review from stdin)' >&2
    exit 1
fi

dsh='/Applications/DeepSeek Harness.app/Contents/Resources/runtime/cli/bin/dsh'
config_root=${DSH_HOME:-$HOME/.dsh}
desktop_patch="$config_root/profiles/desktop/cordis.patch.yml"
desktop_credentials="$config_root/.credentials.yaml"

if [[ ! -x "$dsh" || ! -r "$desktop_patch" || ! -r "$desktop_credentials" ]]; then
    printf '%s\n' 'DeepSeek Harness CLI or its desktop model configuration is unavailable.' >&2
    exit 1
fi

scratch=$(mktemp -d "${TMPDIR:-/tmp}/dsh-huawei-review.XXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
mkdir "$scratch/home" "$scratch/tmp"

/usr/bin/ruby -ryaml -ruri - "$desktop_patch" "$desktop_credentials" "$scratch" "$dsh" 3<&0 <<'RUBY'
begin
  config = YAML.safe_load(File.read(ARGV[0]))
  adapter = config.find { |row| row['id'] == 'llm-pi-ai' }
  provider = adapter.fetch('config').fetch('providers').fetch('huaweiyun')
  endpoint = URI.parse(provider.fetch('baseURL'))
  unless endpoint.scheme == 'https' && endpoint.host == 'api.modelarts-maas.com' &&
      endpoint.userinfo.nil? && endpoint.query.nil? && endpoint.fragment.nil? &&
      provider.fetch('apiKeyEnv') == 'HUAWEIYUN_API_KEY'
    abort 'The desktop Huawei endpoint does not match api.modelarts-maas.com.'
  end
  model_name = 'deepseek-v4.1-flash-1017'
  model = provider.fetch('models').find { |row| row['id'] == model_name }
  abort 'The Huawei DeepSeek model was not found in the desktop configuration.' unless model
  provider = provider.slice('api', 'apiKeyEnv', 'baseURL')
  review_model = model.slice('id', 'input', 'name')
  # Huawei defaults this model to thinking mode. Bounded review batches need
  # an explicit non-thinking request so a long generation cannot hold a slot.
  review_model['compat'] = { 'thinkingFormat' => 'deepseek', 'supportsDeveloperRole' => false }
  review_model['reasoningEfforts'] = { 'off' => 'off', 'high' => 'high' }
  provider['models'] = [review_model]

  credentials = YAML.safe_load(File.read(ARGV[1]))
  key = credentials.fetch('refs').fetch('HUAWEIYUN_API_KEY')
  abort 'The Huawei credential is absent from the desktop store.' unless key.is_a?(String) && !key.empty?
  patch = [
    { 'id' => 'llm-pi-ai', 'config' => { 'providers' => { 'huaweiyun' => provider } } },
    { 'id' => 'agent-default-model', 'config' => {
      'provider' => 'huaweiyun', 'model' => model_name, 'reasoningEffort' => 'off'
    } }
  ]
  disabled = %w[
    session-log-deepseek session-telemetry-otel skill-filesystem tool-plugin-manager
    tool-working-directory tool-bash tool-pwsh tool-jobs tool-fs tool-fs-search
    tool-skill tool-agent-team tool-subagent-control tool-subagent tool-subagent-fork
    tool-workflow tool-todo tool-goal tool-web
  ]
  disabled.each { |id| patch << { 'id' => id, 'disabled' => true } }
  File.write(File.join(ARGV[2], 'huawei.yml'), YAML.dump(patch).delete_prefix("---\n"))
rescue Psych::Exception, KeyError, TypeError, NoMethodError, URI::InvalidURIError
  abort 'Could not parse the Huawei model settings or credential reference in the DSH desktop profile.'
end

scratch = ARGV[2]
environment = {
  'PATH' => '/usr/bin:/bin:/usr/sbin:/sbin',
  'HOME' => File.join(scratch, 'home'), 'DSH_HOME' => File.join(scratch, 'home'),
  'TMPDIR' => File.join(scratch, 'tmp'), 'HUAWEIYUN_API_KEY' => key
}
system(environment, ARGV[3], '--profile', 'headless', '--patch', File.join(scratch, 'huawei.yml'),
       '--permission-mode', 'read-only', '--approval-policy', 'never', '-',
       in: IO.for_fd(3), unsetenv_others: true)
exit($?.exitstatus || 1)
RUBY
