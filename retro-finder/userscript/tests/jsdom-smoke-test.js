const {JSDOM}=require('jsdom');
const dom=new JSDOM('<!doctype html><body></body>',{url:'https://www.gamestop.com/',runScripts:'outside-only',pretendToBeVisual:true});
const w=dom.window;
// fake network
w.fetch=async(u)=>{u=String(u);
 if(u.includes('cnstrc')) return {ok:true,json:async()=>({response:{total_num_results:2,facets:[{name:'platform',options:[{value:'Nintendo 64',count:298},{value:'Xbox',count:800}]},{name:'condition',options:[{value:'New',count:5}]}],results:[{value:'Mario - Nintendo 64',data:{variation_id:'1',platform:'Nintendo 64',condition:'Pre-Owned',price:10,url:'/x',image_url:'i?$thumb$'}},{value:'Zelda - Nintendo 64',data:{variation_id:'2',platform:'Nintendo 64',condition:'Pre-Owned',price:20,url:'/y',image_url:'i?$thumb$'}}]}})};
 if(u.includes('Tile-Get')) return {ok:true,json:async()=>({productsJSON:{'1':{availability:{available:true},price:{base:'9.99',pro:'9.49'}}}})};
 if(u.includes('FindStores')){ const has1=/products=[^&]*1%3A1/.test(u); return {ok:true,json:async()=>({searchKey:{lat:37.6,long:-122.4},stores: has1||!u.includes('products')?[{ID:'9',name:'Test - GAMESTOP',latitude:37.7,longitude:-122.4,productsInCartAvailable: u.includes('products')?1:0,city:'SF',stateCode:'CA',postalCode:'94132'}]:[]})}; }
 throw new Error('unexpected '+u);};
w.requestAnimationFrame=f=>setTimeout(f,0);
const src=require('fs').readFileSync(''+require('path').join(__dirname,'../build/GameStop Retro Finder.user.js')+'','utf8');
w.localStorage.setItem('grf_settings_v1',JSON.stringify({zip:'94128',radius:200,platforms:['Nintendo 64']}));
w.eval(src);
w.__GRF.open();
setTimeout(()=>{
 const root=w.document.getElementById('grf-host').shadowRoot;
 const st=w.__GRF.st;
 console.log('items',[...st.items.values()].map(i=>[i.name,i.online,i.storeIds,i.checked]));
 console.log('counts',root.querySelector('.counts').textContent);
 console.log('chips',[...root.querySelectorAll('.chip')].map(c=>c.textContent+(c.classList.contains('on')?'*':'')));
 console.log('filters open?',root.querySelector('.filters').className);
 root.querySelector('[data-a=filters]').click();
 console.log('after toggle',root.querySelector('.filters').className);
 root.querySelector('[data-pid="1"]').click();
 console.log('detail',root.querySelector('.detail .st-row')?.textContent.replace(/\s+/g,' '));
 root.querySelector('[data-a=tab-stores]').click();
 console.log('stores',root.querySelector('.body').textContent.replace(/\s+/g,' ').slice(0,200));
 process.exit(0);
},1500);
