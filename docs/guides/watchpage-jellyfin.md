# Anime no Homedroid + Jellyfin

O Homedroid instala e inicia o Jellyfin por padrão na primeira execução do servidor. Ele cria as bibliotecas `Movies`, `Shows` e `Anime`. O Jellyfin permite assistir na TV, no celular, no navegador e nos aplicativos oficiais.

Não é necessário instalar um plugin de player separado. Coloque os arquivos em `Media/Anime` e conclua a configuração inicial do usuário no Jellyfin.

## Arquivo

Se você também usa um `WatchPage.jsx` separado, use `jellyfinService_homedroid.js` no lugar do `shinokaiService_modificado.js`.

## Configuração

Depois de importar o serviço, configure o endereço do Jellyfin antes de chamar as funções:

```js
import {
  configurarJellyfin,
  buscarAnimePorNome,
  carregarEpisodiosPaginados,
  obterLinkPlay
} from './jellyfinService_homedroid.js'

configurarJellyfin({
  // No próprio celular: http://127.0.0.1:8096
  // Em outro dispositivo da rede: http://IP_DO_CELULAR:8096
  url: 'http://192.168.1.50:8096',
  username: 'seu-usuario-jellyfin',
  password: 'sua-senha-jellyfin'
})
```

O Jellyfin do Homedroid usa a porta `8096` por padrão. O celular que executa o site precisa conseguir acessar esse endereço. Se o site estiver hospedado em outro dispositivo, `127.0.0.1` aponta para esse outro dispositivo, não para o celular do Homedroid.

Também é possível autenticar com um token:

```js
configurarJellyfin({
  url: 'http://192.168.1.50:8096',
  apiKey: 'SEU_TOKEN_DO_JELLYFIN'
})
```

O módulo exporta as mesmas três funções principais do script anterior. A busca procura itens do tipo `Series` na biblioteca `Anime` ou em outra biblioteca de séries do Jellyfin.

## Observação

O script original tinha uma referência a `ACCESS_PASSWORD`, embora a constante declarada fosse `AES_KEY_B64`. Essa parte não é usada no adaptador Jellyfin, pois a autenticação agora é feita pelo próprio Jellyfin.
