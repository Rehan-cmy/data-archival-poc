package com.lifetrenz.darp.web;

import com.lifetrenz.darp.archive.ArchiveConfigService;
import com.lifetrenz.darp.archive.ArchiveViews;
import com.lifetrenz.darp.archive.PreviewService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/archive-configs")
public class ArchiveConfigController {

    private final ArchiveConfigService service;
    private final PreviewService previews;

    public ArchiveConfigController(ArchiveConfigService service, PreviewService previews) {
        this.service = service;
        this.previews = previews;
    }

    @GetMapping
    public List<ArchiveViews.ConfigView> list(@RequestParam(required = false) Long environmentId) {
        return service.list(environmentId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ArchiveViews.ConfigView create(@RequestBody ArchiveViews.ConfigRequest request) {
        return service.create(request);
    }

    @GetMapping("/{id}")
    public ArchiveViews.ConfigView get(@PathVariable long id) {
        return service.get(id);
    }

    @PutMapping("/{id}")
    public ArchiveViews.ConfigView updateDraft(@PathVariable long id, @RequestBody ArchiveViews.ConfigRequest request) {
        return service.updateDraft(id, request);
    }

    @PostMapping("/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public ArchiveViews.ConfigView newVersion(@PathVariable long id) {
        return service.newVersion(id);
    }

    @PostMapping("/{id}/activate")
    public ArchiveViews.ConfigView activate(@PathVariable long id,
                                            @RequestBody ArchiveViews.ActivateRequest request) {
        return service.activate(id, request);
    }

    @PostMapping("/{id}/deactivate")
    public ArchiveViews.ConfigView deactivate(@PathVariable long id) {
        return service.deactivate(id);
    }

    @PutMapping("/{id}/schedule")
    public ArchiveViews.ConfigView schedule(@PathVariable long id, @RequestBody ArchiveViews.ScheduleRequest request) {
        return service.schedule(id, request);
    }

    @PutMapping("/{id}/hold")
    public ArchiveViews.ConfigView hold(@PathVariable long id, @RequestBody ArchiveViews.HoldRequest request) {
        return service.hold(id, request);
    }

    @PostMapping("/{id}/preview")
    public ArchiveViews.PreviewView preview(@PathVariable long id) {
        return previews.preview(id);
    }
}
