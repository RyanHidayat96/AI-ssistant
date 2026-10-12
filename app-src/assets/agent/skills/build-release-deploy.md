# Build, release, deploy

Use for compiling, packaging, signing, installing, or delivering software changes.

1. Discover authoritative source tree, build pipeline, required SDK/JDK/tool versions, signing assumptions, target artifact, and deploy target.
2. Clean only task-owned outputs. Preserve source, prior artifact, signing material, and install state needed for rollback.
3. Build once with narrow target; capture artifact path, version, size, metadata, and signature result.
4. Install/launch only when requested, then verify requested behavior rather than compile success alone.

Report exact artifact, installation state, launch result, behavior verification, and rollback route.
