package services

import javax.inject.{Inject, Singleton}

import org.apache.pekko.actor.ActorSystem
import play.api.libs.concurrent.CustomExecutionContext

/** Thread pool for the blocking calls to the ENTSO-E API (configured as `entsoe-dispatcher`). Separate from the Elia
  * pool: ENTSO-E requests take 10 to 20 seconds and must not hold up the retrieval of Elia data.
  */
@Singleton
class EntsoeExecutionContext @Inject() (system: ActorSystem) extends CustomExecutionContext(system, "entsoe-dispatcher")
