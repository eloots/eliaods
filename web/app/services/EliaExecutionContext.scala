package services

import javax.inject.{Inject, Singleton}

import org.apache.pekko.actor.ActorSystem
import play.api.libs.concurrent.CustomExecutionContext

/** Thread pool for the blocking calls to the Elia open data API (configured as `elia-dispatcher`) */
@Singleton
class EliaExecutionContext @Inject() (system: ActorSystem) extends CustomExecutionContext(system, "elia-dispatcher")
