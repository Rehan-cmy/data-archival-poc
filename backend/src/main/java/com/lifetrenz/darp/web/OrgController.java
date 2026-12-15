package com.lifetrenz.darp.web;

import com.lifetrenz.darp.org.OrgQueryService;
import com.lifetrenz.darp.org.OrgSyncService;
import com.lifetrenz.darp.org.OrgViews;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/environments/{environmentId}")
public class OrgController {

    private final OrgSyncService sync;
    private final OrgQueryService query;

    public OrgController(OrgSyncService sync, OrgQueryService query) {
        this.sync = sync;
        this.query = query;
    }

    @PostMapping("/org-sync")
    public OrgViews.RunView sync(@PathVariable long environmentId) {
        return sync.sync(environmentId);
    }

    @GetMapping("/org-sync-runs")
    public List<OrgViews.RunView> runs(@PathVariable long environmentId, @RequestParam(required = false) Integer limit) {
        return query.runs(environmentId, limit);
    }

    @GetMapping("/org-tree")
    public OrgViews.TreeView tree(@PathVariable long environmentId) {
        return query.tree(environmentId);
    }
}
