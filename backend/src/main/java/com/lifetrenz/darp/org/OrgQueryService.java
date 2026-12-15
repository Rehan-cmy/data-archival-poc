package com.lifetrenz.darp.org;

import com.lifetrenz.darp.registry.NotFoundException;
import com.lifetrenz.darp.registry.RegistryRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** Read side: run history and the customer -> business -> site tree with server-computed tags. */
@Service
public class OrgQueryService {

    static final int DEFAULT_LIMIT = 20;
    static final int MAX_LIMIT = 100;

    private final RegistryRepository registry;
    private final OrgRepository repo;

    public OrgQueryService(RegistryRepository registry, OrgRepository repo) {
        this.registry = registry;
        this.repo = repo;
    }

    public List<OrgViews.RunView> runs(long environmentId, Integer limit) {
        requireEnvironment(environmentId);
        int n = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(MAX_LIMIT, limit));
        return repo.runsOf(environmentId, n);
    }

    public OrgViews.TreeView tree(long environmentId) {
        requireEnvironment(environmentId);
        var customers = repo.customers(environmentId);
        var businesses = repo.businesses(environmentId);
        var regions = repo.regions(environmentId);
        var sites = repo.sites(environmentId);

        List<OrgViews.CustomerNode> nodes = new ArrayList<>();
        customers.values().stream().sorted(Comparator.comparingLong(OrgRows.CustomerRow::id)).forEach(c -> {
            List<OrgViews.BusinessNode> businessNodes = new ArrayList<>();
            businesses.values().stream().filter(b -> Objects.equals(b.customerId(), c.id()))
                    .sorted(Comparator.comparingLong(OrgRows.BusinessRow::id)).forEach(b -> {
                        List<OrgViews.SiteNode> siteNodes = sites.values().stream()
                                .filter(s -> Objects.equals(s.businessId(), b.id()))
                                .sorted(Comparator.comparingLong(OrgRows.SiteRow::id))
                                .map(s -> siteNode(s, regions)).toList();
                        businessNodes.add(new OrgViews.BusinessNode(b.id(), b.name(), b.identifier(), b.active(),
                                inactiveTag(b.active()), siteNodes));
                    });
            nodes.add(new OrgViews.CustomerNode(c.id(), c.name(), c.active(), inactiveTag(c.active()), businessNodes));
        });
        return new OrgViews.TreeView(environmentId, repo.lastSuccessfulSync(environmentId).orElse(null), nodes);
    }

    /** A region resolves only when region_id points to an ACTIVE REGN row; the master name always wins. */
    static OrgViews.SiteNode siteNode(OrgRows.SiteRow s, Map<Long, OrgRows.RegionRow> regions) {
        OrgRows.RegionRow region = s.regionId() == null ? null : regions.get(s.regionId());
        boolean resolved = region != null && region.active();
        List<String> tags = new ArrayList<>();
        if (!resolved) {
            tags.add(OrgViews.NO_REGION);
        }
        if (s.timeZone() == null || s.timeZone().isBlank()) {
            tags.add(OrgViews.NO_TIME_ZONE);
        }
        if (!s.active()) {
            tags.add(OrgViews.INACTIVE);
        }
        return new OrgViews.SiteNode(s.id(), s.name(), s.aliasname(), s.active(), s.regionId(),
                resolved ? region.name() : null, s.timeZone(), s.isLab(), s.isExternalClinic(), tags);
    }

    private static List<String> inactiveTag(boolean active) {
        return active ? List.of() : List.of(OrgViews.INACTIVE);
    }

    private void requireEnvironment(long id) {
        if (!registry.environmentExists(id)) {
            throw new NotFoundException("Environment", id);
        }
    }
}
