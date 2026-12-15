package com.lifetrenz.darp.org;

import com.lifetrenz.darp.registry.ResolvedConnection;

/** Seam: where organisation data comes from. The only real implementation reads the core DB. */
public interface OrgSource {

    OrgSnapshot read(ResolvedConnection core);
}
