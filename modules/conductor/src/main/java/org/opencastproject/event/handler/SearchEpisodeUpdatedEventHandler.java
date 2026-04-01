/*
 * Licensed to The Apereo Foundation under one or more contributor license
 * agreements. See the NOTICE file distributed with this work for additional
 * information regarding copyright ownership.
 *
 *
 * The Apereo Foundation licenses this file to you under the Educational
 * Community License, Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of the License
 * at:
 *
 *   http://opensource.org/licenses/ecl2.txt
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.  See the
 * License for the specific language governing permissions and limitations under
 * the License.
 *
 */

package org.opencastproject.event.handler;

import org.opencastproject.mediapackage.Catalog;
import org.opencastproject.mediapackage.MediaPackage;
import org.opencastproject.mediapackage.MediaPackageElements;
import org.opencastproject.message.broker.api.assetmanager.AssetManagerItem;
import org.opencastproject.metadata.dublincore.DublinCore;
import org.opencastproject.metadata.dublincore.DublinCoreCatalog;
import org.opencastproject.metadata.dublincore.DublinCoreCatalogService;
import org.opencastproject.search.api.SearchException;
import org.opencastproject.search.api.SearchService;
import org.opencastproject.security.api.Organization;
import org.opencastproject.security.api.SecurityService;
import org.opencastproject.security.api.UnauthorizedException;
import org.opencastproject.security.api.User;
import org.opencastproject.security.util.SecurityUtil;
import org.opencastproject.util.NotFoundException;
import org.opencastproject.workspace.api.Workspace;

import com.entwinemedia.fn.data.Opt;

import org.apache.commons.io.FilenameUtils;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;

/**
 * Refreshes the search copy of an episode after an archived snapshot update.
 */
@Component(
    immediate = true,
    service = {
        SearchEpisodeUpdatedEventHandler.class
    },
    property = {
        "service.description=Search Episode Updated Event Handler"
    }
)
public class SearchEpisodeUpdatedEventHandler {

  /** The logger */
  protected static final Logger logger = LoggerFactory.getLogger(SearchEpisodeUpdatedEventHandler.class);

  /** The search service */
  protected SearchService searchService = null;

  /** Dublin core catalog service */
  protected DublinCoreCatalogService dublinCoreService = null;

  /** The security service */
  protected SecurityService securityService = null;

  /** The workspace */
  protected Workspace workspace = null;

  /** The system account to use for running asynchronous events */
  protected String systemAccount = null;

  /**
   * OSGI callback for component activation.
   *
   * @param bundleContext
   *          the OSGI bundle context
   */
  @Activate
  protected void activate(BundleContext bundleContext) {
    this.systemAccount = bundleContext.getProperty("org.opencastproject.security.digest.user");
  }

  public void handleEvent(AssetManagerItem.TakeSnapshot snapshotItem) {
    logger.debug("Handling update event for media package {}", snapshotItem.getId());

    final User prevUser = securityService.getUser();
    final Organization prevOrg = securityService.getOrganization();

    try {
      securityService.setUser(SecurityUtil.createSystemUser(systemAccount, prevOrg));

      Opt<DublinCoreCatalog> episodeDcOpt = snapshotItem.getEpisodeDublincore();
      if (episodeDcOpt.isNone()) {
        logger.debug("Skipping search update for media package {} because no episode dublincore was provided",
            snapshotItem.getId());
        return;
      }

      MediaPackage searchMp = searchService.get(snapshotItem.getId());
      Catalog[] episodeCatalogs = searchMp.getCatalogs(MediaPackageElements.EPISODE);
      if (episodeCatalogs.length == 0) {
        logger.debug("Skipping search update for media package {} because the published search copy has no episode "
            + "catalog", snapshotItem.getId());
        return;
      }

      DublinCoreCatalog episodeDc = episodeDcOpt.get();
      searchMp.setTitle(episodeDc.getFirst(DublinCore.PROPERTY_TITLE));
      searchMp.setSeries(episodeDc.getFirst(DublinCore.PROPERTY_IS_PART_OF));
      if (searchMp.getSeries() == null) {
        searchMp.setSeriesTitle(null);
      }

      for (Catalog episodeCatalog : episodeCatalogs) {
        String filename = FilenameUtils.getName(episodeCatalog.getURI().toString());
        URI uri = workspace.put(searchMp.getIdentifier().toString(), episodeCatalog.getIdentifier(), filename,
            dublinCoreService.serialize(episodeDc));
        episodeCatalog.setURI(uri);
        episodeCatalog.setChecksum(null);
      }

      searchService.addSynchronously(searchMp);
    } catch (NotFoundException e) {
      logger.debug("Skipping search update for media package {} because it is not currently in the search index",
          snapshotItem.getId());
    } catch (UnauthorizedException | IOException | SearchException e) {
      logger.warn("Unable to update search metadata for media package {}: {} {}",
          snapshotItem.getId(), e.getClass().getSimpleName(), e.getMessage());
    } finally {
      securityService.setOrganization(prevOrg);
      securityService.setUser(prevUser);
    }
  }

  @Reference
  public void setSearchService(SearchService searchService) {
    this.searchService = searchService;
  }

  @Reference
  public void setDublinCoreCatalogService(DublinCoreCatalogService dublinCoreService) {
    this.dublinCoreService = dublinCoreService;
  }

  @Reference
  public void setSecurityService(SecurityService securityService) {
    this.securityService = securityService;
  }

  @Reference
  public void setWorkspace(Workspace workspace) {
    this.workspace = workspace;
  }
}
