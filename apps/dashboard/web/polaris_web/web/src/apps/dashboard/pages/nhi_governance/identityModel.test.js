import { matchingAgentNames } from './identityModel'

test('display labels find canonical keys and raw client tags', () => {
    expect(matchingAgentNames('Claude CLI')).toEqual(expect.arrayContaining(['claude-code', 'claude-cli-user']))
    expect(matchingAgentNames('  codex CLI ')).toEqual(expect.arrayContaining(['codex1', 'codex-cli', 'codexcli']))
    expect(matchingAgentNames('')).toBeUndefined()
    expect(matchingAgentNames('no such agent')).toBeUndefined()
})
