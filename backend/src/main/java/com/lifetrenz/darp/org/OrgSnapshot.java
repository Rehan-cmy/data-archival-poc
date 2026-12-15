package com.lifetrenz.darp.org;

import java.util.List;

/** Everything one read of the core DB returned, taken in a single consistent transaction. */
public record OrgSnapshot(List<OrgRows.CustomerRow> customers, List<OrgRows.BusinessRow> businesses,
                          List<OrgRows.RegionRow> regions, List<OrgRows.SiteRow> sites) {
}
