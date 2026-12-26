import { ApiError } from './errors.js';
const IMAGE_TYPES = ['image/jpeg', 'image/png', 'image/webp', 'image/gif'];
export async function upload(ctx, request, sessionId, params, limit, signal) {
    const tooLarge = new ApiError(413, 'upload-too-large', `Attachments are limited to ${Math.floor(limit / 1_048_576)} MB.`);
    if (Number(request.headers['content-length'] ?? 0) > limit)
        throw tooLarge;
    const name = params.get('name')?.slice(0, 200) || undefined;
    const mediaType = request.headers['content-type'] ?? '';
    const image = params.get('kind') === 'image';
    if (image && !IMAGE_TYPES.includes(mediaType))
        throw new ApiError(400, 'attachment-invalid', 'That image type is not supported.');
    // The declared length can be absent or wrong, so count what actually arrives.
    let size = 0;
    async function* bounded() {
        for await (const chunk of request) {
            size += chunk.length;
            if (size > limit)
                throw tooLarge;
            yield chunk;
        }
    }
    const options = { sessionId, data: bounded(), signal, ...(name === undefined ? {} : { name }) };
    try {
        const stored = image
            ? await ctx.fileUploads.uploadImageStream({ ...options, mediaType })
            : await ctx.fileUploads.uploadStream(options);
        return { receiptId: stored.receiptId };
    }
    catch (error) {
        // DSH wraps errors thrown by the source stream.
        if (size > limit)
            throw tooLarge;
        throw error;
    }
}
