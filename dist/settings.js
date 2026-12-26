import { ApiError } from './errors.js';
export async function modelChoices(ctx) {
    const catalog = await ctx.sessionController.modelCatalog();
    // Provider failures are left out: their messages can carry endpoint details.
    return {
        groups: catalog.groups.map(({ id, name, models }) => ({
            provider: id,
            name,
            models: models.map(model => ({
                model: model.id,
                name: model.name,
                efforts: (model.reasoning?.efforts ?? []).map(effort => ({ id: effort.id, name: effort.name })),
            })),
        })),
    };
}
export function permissionChoices(ctx) {
    return { options: ctx.permissionPresets.catalog().options.map(({ value, name, description }) => ({ value, name, description })) };
}
export async function sessionSettings(ctx, sessionId, signal) {
    const projections = await ctx.sessionController.projections({ sessionId }, signal);
    if (projections === null)
        throw new ApiError(404, 'session-not-found', 'The requested Session is not available.');
    const model = projections.values.modelSelection?.next ?? (await ctx.sessionController.modelCatalog()).default;
    return { model, permission: projections.values.permissions?.currentValue ?? null };
}
export async function selectModel(ctx, sessionId, body) {
    const { provider, model, reasoningEffort } = body;
    if (typeof provider !== 'string' || typeof model !== 'string' || provider === '' || model === ''
        || (reasoningEffort !== undefined && typeof reasoningEffort !== 'string')) {
        throw new ApiError(400, 'validation-failed', 'provider and model are required.');
    }
    const { selected } = await ctx.sessionController.selectModel({
        sessionId, provider, model, ...(reasoningEffort === undefined ? {} : { reasoningEffort }),
    });
    return { model: selected };
}
export async function setPermission(ctx, sessionId, preset, signal) {
    if (typeof preset !== 'string' || !ctx.permissionPresets.catalog().options.some(option => option.value === preset)) {
        throw new ApiError(400, 'validation-failed', 'Unknown permission preset.');
    }
    const found = await ctx.sessionController.resolveAgent(sessionId);
    if ('error' in found)
        throw found.error;
    // The command path also tells the Agent that its approval policy changed.
    const execution = await ctx.commands.execute(found.agent, `/permission ${preset}`, [], signal);
    if (execution?.result.kind !== 'success')
        throw new ApiError(409, 'permission-unchanged', 'DSH did not change the permission.');
    return { permission: preset };
}
