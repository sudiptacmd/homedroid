(function(root){
  const list = value => {
    if (Array.isArray(value)) return value
    if (!value || typeof value !== 'object') return []
    for (const key of ['data','items','results','medias','media']) if (Array.isArray(value[key])) return value[key]
    return value.data && typeof value.data === 'object' ? list(value.data) : []
  }
  const text = (value, fallback='') => String(value ?? fallback).trim()
  const image = item => text(item?.poster || item?.posterUrl || item?.cover || item?.coverUrl || item?.image || item?.thumbnail || item?.banner)
  const title = item => text(item?.title || item?.name || item?.originalTitle || 'Filme')
  const id = item => text(item?.id || item?.mediaId || item?._id || item?.slug)
  const normalize = item => item && typeof item === 'object' ? ({...item, id:id(item), title:title(item), image:image(item), score:item.score ?? item.rating ?? item.voteAverage ?? null}) : null
  const stream = value => {
    const root = value?.data && typeof value.data === 'object' ? value.data : value
    return text(root?.source || root?.url || root?.stream || root?.sourceMp4)
  }
  const resources = metadata => {
    const root = metadata?.data && typeof metadata.data === 'object' ? metadata.data : metadata
    const episodes = Array.isArray(root?.episodes) ? root.episodes : []
    if (episodes.length) return episodes
    const seasons = Array.isArray(root?.seasons) ? root.seasons : []
    return seasons.flatMap(season => Array.isArray(season.episodes) ? season.episodes : [])
  }
  root.MovieCore = {list,text,image,title,id,normalize,stream,resources}
  if (typeof module !== 'undefined') module.exports = root.MovieCore
})(typeof window !== 'undefined' ? window : globalThis)
